package org.ctc.domain.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.SignupEntryForm;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.SignupWindow;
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

/** Takes team signups from the public website for the season that is open for them, and from admins for any season. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamSignupService {

    private static final int MAX_OPEN_SIGNUPS = 200;
    private static final String BASE64 = ";base64,";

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
        byte[] png = converted(logo);
        return inTransaction(() -> store(signup, seasonId, png));
    }

    /** An empty form for a signup that came now. */
    public SignupEntryForm newEntry(UUID seasonId) {
        return SignupEntryForm.of(seasonId, clock.instant());
    }

    /**
     * Stores a signup that an admin enters, whether or not the season takes signups. The limit of open ones holds back
     * strangers, so it does not count here, and nobody is notified. Contacts may be missing. Removes empty people from the form.
     *
     * @throws SignupRejectedException when the signup is invalid, a duplicate or a backup is being imported
     */
    public TeamSignup enter(SignupEntryForm form) {
        requireLogoSize(form);
        form.dropEmptyPeople();
        var signup = withoutContactCheck(form.toRequest());
        link(signup, form);
        signup.setSubmittedAt(submittedAt(form));
        byte[] logo = uploaded(form.getLogo());
        UUID seasonId = form.getSeasonId();
        if (seasonId == null) throw SignupText.invalid("seasonId", "Choose a season.");
        if (imports.isLocked()) throw busy();
        // Before the first query, because an admin request keeps its database connection from then on.
        byte[] png = converted(logo);
        return inTransaction(() -> {
            var season = seasons.findByIdForUpdate(seasonId).orElseThrow(TeamSignupService::unknownSeason);
            requireUnique(signup, openSignups(seasonId));
            return save(signup, season, png);
        });
    }

    /**
     * Refuses a logo by the length of its text, so that a page need not send it back.
     *
     * @throws SignupRejectedException when the logo is too large
     */
    public void requireLogoSize(SignupEntryForm form) {
        String logo = form.getLogo();
        if (logo != null && logo.length() - logo.indexOf(',') - 1 > 4 * ((SignupLogoConverter.MAX_BYTES + 2) / 3)) throw SignupLogoConverter.tooLarge();
    }

    private static void link(TeamSignup signup, SignupEntryForm form) {
        for (int index = 0; index < signup.getPeople().size(); index++) {
            signup.getPeople().get(index).setDiscordUserId(SignupText.discordUserId("people[" + index + "].discordUserId",
                    "person " + (index + 1), form.getPeople().get(index).getDiscordUserId()));
        }
    }

    private Instant submittedAt(SignupEntryForm form) {
        Instant now = clock.instant();
        Instant submitted = form.submittedInstant();
        if (submitted == null) return now;
        if (!SignupWindow.isPlausible(submitted)) {
            throw SignupText.invalid("submittedAt", "Enter a date between " + SignupWindow.FIRST_YEAR + " and " + SignupWindow.LAST_YEAR + ".");
        }
        if (submitted.isAfter(now)) throw SignupText.invalid("submittedAt", "The date must not be in the future.");
        return submitted;
    }

    /** The bytes of an image data URL, or null without one. */
    private static byte[] uploaded(String dataUrl) {
        if (dataUrl == null || dataUrl.isBlank()) return null;
        int start = dataUrl.indexOf(BASE64);
        if (!dataUrl.startsWith("data:") || start < 0) throw unreadableLogo();
        try {
            byte[] logo = Base64.getDecoder().decode(dataUrl.substring(start + BASE64.length()));
            if (logo.length == 0) throw SignupText.invalid("logo", "The logo file is empty.");
            return logo;
        } catch (IllegalArgumentException damaged) {
            throw unreadableLogo();
        }
    }

    private byte[] converted(byte[] logo) {
        return logo == null || logo.length == 0 ? new byte[0] : logos.convert(logo);
    }

    private TeamSignup inTransaction(Supplier<TeamSignup> work) {
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        // An import waits for writers, so a public signup counts as one only now; an admin request does from its start.
        if (!imports.tryEnterWriter()) throw busy();
        try {
            return transaction.execute(status -> work.get());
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
        signup.setSubmittedAt(now);
        var saved = save(signup, season, png);
        events.publishEvent(new TeamSignupReceived(saved.getId()));
        return saved;
    }

    private TeamSignup save(TeamSignup signup, Season season, byte[] png) {
        signup.setSeason(season);
        var saved = signups.saveAndFlush(signup);
        if (png.length > 0) saved.setLogoUrl(storeLogo(saved.getId(), png));
        log.info("Stored team signup {} for season {}", saved.getId(), season.getId());
        return saved;
    }

    /** Refuses a signup whose names another open signup of the season has, or that exceeds the limit of open ones. */
    void requireAccepted(TeamSignup signup, UUID seasonId) {
        var open = openSignups(seasonId);
        requireUnique(signup, open);
        if (open.size() >= MAX_OPEN_SIGNUPS) {
            throw new SignupRejectedException(Reason.FULL, null, "No more signups can be taken at the moment. Please try again later.");
        }
    }

    private List<TeamSignup> openSignups(UUID seasonId) {
        return signups.findBySeasonIdAndStatus(seasonId, SignupStatus.OPEN);
    }

    private static void requireUnique(TeamSignup signup, List<TeamSignup> open) {
        String name = SignupText.key(signup.getName());
        if (open.stream().anyMatch(other -> SignupText.key(other.getName()).equals(name))) {
            throw new SignupRejectedException(Reason.DUPLICATE, "name", "A team with this name has already signed up.");
        }
        String shortName = SignupText.key(signup.getShortName());
        if (open.stream().anyMatch(other -> SignupText.key(other.getShortName()).equals(shortName))) {
            throw new SignupRejectedException(Reason.DUPLICATE, "shortName", "A team with this short name has already signed up.");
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
        var signup = withoutContactCheck(request);
        requireContacts(signup);
        return signup;
    }

    /** The signup of a request whose texts, colors and people are valid, but which may lack the contacts a team must name. */
    private static TeamSignup withoutContactCheck(SignupRequest request) {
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
    }

    private static void requireContacts(TeamSignup signup) {
        requireRole(signup, TeamRole.MANAGER, "manager", "Enter at least one team manager.");
        requireRole(signup, TeamRole.STEWARD, "steward", "Enter at least one team steward.");
        if (signup.getPeople().stream().allMatch(person -> person.getDiscordName() == null)) {
            throw SignupText.invalid("discordName", "Enter the Discord name of at least one person.");
        }
    }

    private static void requireRole(TeamSignup signup, TeamRole role, String field, String message) {
        if (signup.getPeople().stream().noneMatch(person -> person.getRole() == role)) throw SignupText.invalid(field, message);
    }

    private static SignupRejectedException unknownSeason() {
        return SignupText.invalid("seasonId", "This season no longer exists. Choose another one.");
    }

    private static SignupRejectedException unreadableLogo() {
        return SignupText.invalid("logo", "The logo could not be read. Choose it again.");
    }

    private static SignupRejectedException closed() {
        return new SignupRejectedException(Reason.CLOSED, null, "Signups are closed.");
    }

    private static SignupRejectedException busy() {
        return new SignupRejectedException(Reason.BUSY, null, "Signups are currently unavailable. Please try again later.");
    }
}
