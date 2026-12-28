package org.ctc.domain.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.SignupRequest.Person;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Takes team signups for the season that is open for them. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamSignupService {

    private static final int MAX_OPEN_SIGNUPS = 200;

    private final SeasonRepository seasons;
    private final TeamSignupRepository signups;
    private final SignupLogoConverter logos;
    private final FileStorageService files;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final PlatformTransactionManager transactions;
    private final ImportLockService imports;

    /**
     * The season that takes signups now.
     *
     * @throws SignupRejectedException as BUSY while a backup is being imported
     */
    public Optional<Season> openSeason() {
        if (imports.isLocked()) throw busy();
        Instant now = clock.instant();
        return seasons.findBySignupOpenTrue().stream().filter(season -> season.acceptsSignups(now)).findFirst();
    }

    /**
     * Refuses a signup like {@link #submit} would for its form or a closed season, but stores nothing.
     *
     * @return the name of the team in the form that would be stored
     */
    public String check(SignupRequest request) {
        requireSeason();
        return validated(request).getName();
    }

    /**
     * Stores a signup and publishes {@link TeamSignupReceived} in the same transaction.
     *
     * @param logo the uploaded image as it came from the sender; null or empty means no logo
     * @throws SignupRejectedException when the signup is invalid, a duplicate or not accepted at the moment
     */
    public TeamSignup submit(SignupRequest request, byte[] logo) {
        var signup = validated(request);
        UUID seasonId = requireSeason();
        requireAccepted(signup, seasonId);
        // The conversion takes seconds, so it runs before the season is locked; the checks repeat under the lock.
        byte[] png = logo == null || logo.length == 0 ? new byte[0] : logos.convert(logo);

        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        // An import waits for writers, so the conversion must not count as one.
        if (!imports.tryEnterWriter()) throw busy();
        try {
            return transaction.execute(status -> store(signup, seasonId, png));
        } finally {
            imports.exitWriter();
        }
    }

    private UUID requireSeason() {
        return openSeason().map(Season::getId).orElseThrow(TeamSignupService::closed);
    }

    private TeamSignup store(TeamSignup signup, UUID seasonId, byte[] png) {
        Instant now = clock.instant();
        var season = seasons.findByIdForUpdate(seasonId).filter(locked -> locked.acceptsSignups(now)).orElseThrow(TeamSignupService::closed);
        requireAccepted(signup, seasonId);
        signup.setSeason(season);
        signup.setSubmittedAt(now);
        var saved = signups.saveAndFlush(signup);
        if (png.length > 0) saved.setLogoUrl(storeLogo(saved.getId(), png));
        events.publishEvent(new TeamSignupReceived(saved.getId()));
        log.info("Stored team signup {} for season {}", saved.getId(), seasonId);
        return saved;
    }

    /** Refuses a signup whose names another open signup of the season has, or that exceeds the limit of open ones. */
    void requireAccepted(TeamSignup signup, UUID seasonId) {
        var open = signups.findBySeasonIdAndStatus(seasonId, SignupStatus.OPEN);
        String name = SignupText.key(signup.getName());
        if (open.stream().anyMatch(other -> SignupText.key(other.getName()).equals(name))) {
            throw new SignupRejectedException(Reason.DUPLICATE, "name", "A team with this name has already signed up.");
        }
        String shortName = SignupText.key(signup.getShortName());
        if (open.stream().anyMatch(other -> SignupText.key(other.getShortName()).equals(shortName))) {
            throw new SignupRejectedException(Reason.DUPLICATE, "shortName", "A team with this short name has already signed up.");
        }
        if (open.size() >= MAX_OPEN_SIGNUPS) {
            throw new SignupRejectedException(Reason.FULL, null, "No more signups can be taken at the moment. Please try again later.");
        }
    }

    private String storeLogo(UUID signupId, byte[] png) {
        try {
            String url = files.storeBytes("signups", signupId, "logo.png", png);
            files.deleteOnRollback(url);
            return url;
        } catch (IOException failure) {
            throw new UncheckedIOException("The logo of team signup " + signupId + " could not be stored", failure);
        }
    }

    private static TeamSignup validated(SignupRequest request) {
        List<Person> people = request.people();
        if (people.size() > TeamSignup.MAX_PEOPLE) {
            throw SignupText.invalid("people", "A signup can name at most " + TeamSignup.MAX_PEOPLE + " people.");
        }
        var signup = new TeamSignup();
        signup.setName(SignupText.requiredName("name", "Team name", request.name(), TeamSignup.MAX_NAME));
        signup.setShortName(SignupText.requiredName("shortName", "Short name", request.shortName(), TeamSignup.MAX_SHORT_NAME));
        signup.setPrimaryColor(SignupText.color("primaryColor", request.primaryColor()));
        signup.setSecondaryColor(SignupText.color("secondaryColor", request.secondaryColor()));
        signup.setAccentColor(SignupText.color("accentColor", request.accentColor()));
        addPeople(signup, people);
        return signup;
    }

    private static void addPeople(TeamSignup signup, List<Person> people) {
        for (int index = 0; index < people.size(); index++) {
            var person = people.get(index);
            String field = "people[" + index + "].";
            if (person.role() == null) throw SignupText.invalid(field + "role", "Choose a role for every person.");
            signup.addPerson(person.role(), SignupText.requiredName(field + "name", "Name", person.name(), TeamSignupPerson.MAX_NAME),
                    SignupText.optional(field + "discordName", "Discord name", person.discordName(), TeamSignupPerson.MAX_NAME));
        }
        requireRole(signup, TeamRole.MANAGER, "manager", "Enter at least one team manager.");
        requireRole(signup, TeamRole.STEWARD, "steward", "Enter at least one team steward.");
        if (signup.getPeople().stream().allMatch(person -> person.getDiscordName() == null)) {
            throw SignupText.invalid("discordName", "Enter the Discord name of at least one person.");
        }
    }

    private static void requireRole(TeamSignup signup, TeamRole role, String field, String message) {
        if (signup.getPeople().stream().noneMatch(person -> person.getRole() == role)) throw SignupText.invalid(field, message);
    }

    private static SignupRejectedException closed() {
        return new SignupRejectedException(Reason.CLOSED, null, "Signups are closed.");
    }

    private static SignupRejectedException busy() {
        return new SignupRejectedException(Reason.BUSY, null, "Signups are currently unavailable. Please try again later.");
    }
}
