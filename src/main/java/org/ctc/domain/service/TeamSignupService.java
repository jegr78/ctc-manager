package org.ctc.domain.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
    private static final int MAX_PEOPLE_IN_TOTAL = 200;
    private static final Pattern COLOR = Pattern.compile("#[0-9a-fA-F]{6}");

    private final SeasonRepository seasons;
    private final TeamSignupRepository signups;
    private final SignupLogoConverter logos;
    private final FileStorageService files;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final PlatformTransactionManager transactions;

    /**
     * Stores a signup and publishes {@link TeamSignupReceived} in the same transaction.
     *
     * @param logo the uploaded image as it came from the sender; null or empty means no logo
     * @throws SignupRejectedException when the signup is invalid, a duplicate or not accepted at the moment
     */
    public TeamSignup submit(SignupRequest request, byte[] logo) {
        var signup = validated(request);
        UUID seasonId = openSeason();
        requireAccepted(signup, seasonId);
        // The conversion takes seconds, so it runs before the season is locked; the checks repeat under the lock.
        byte[] png = logo == null || logo.length == 0 ? new byte[0] : logos.convert(logo);

        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(status -> store(signup, seasonId, png));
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

    private void requireAccepted(TeamSignup signup, UUID seasonId) {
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

    private UUID openSeason() {
        Instant now = clock.instant();
        return seasons.findBySignupOpenTrue().stream().filter(season -> season.acceptsSignups(now)).findFirst()
                .map(Season::getId).orElseThrow(TeamSignupService::closed);
    }

    private static TeamSignup validated(SignupRequest request) {
        List<Person> people = request.people();
        if (people.size() > MAX_PEOPLE_IN_TOTAL) {
            throw invalid("people", "A signup can name at most " + MAX_PEOPLE_IN_TOTAL + " people.");
        }
        var signup = new TeamSignup();
        signup.setName(name("name", "Team name", request.name(), TeamSignup.MAX_NAME));
        signup.setShortName(required("shortName", "Short name", request.shortName(), TeamSignup.MAX_SHORT_NAME));
        signup.setPrimaryColor(color("primaryColor", request.primaryColor()));
        signup.setSecondaryColor(color("secondaryColor", request.secondaryColor()));
        signup.setAccentColor(color("accentColor", request.accentColor()));
        addPeople(signup, people);
        return signup;
    }

    private static void addPeople(TeamSignup signup, List<Person> people) {
        for (int index = 0; index < people.size(); index++) {
            var person = people.get(index);
            String field = "people[" + index + "].";
            if (person.role() == null) throw invalid(field + "role", "Choose a role for every person.");
            signup.addPerson(person.role(), name(field + "name", "Name", person.name(), TeamSignupPerson.MAX_NAME),
                    limited(field + "discordName", "Discord name", person.discordName(), TeamSignupPerson.MAX_NAME));
        }
        requireRole(signup, TeamRole.MANAGER, "manager", "Enter at least one team manager.");
        requireRole(signup, TeamRole.STEWARD, "steward", "Enter at least one team steward.");
        if (signup.getPeople().stream().allMatch(person -> person.getDiscordName() == null)) {
            throw invalid("discordName", "Enter the Discord name of at least one person.");
        }
    }

    private static void requireRole(TeamSignup signup, TeamRole role, String field, String message) {
        if (signup.getPeople().stream().noneMatch(person -> person.getRole() == role)) throw invalid(field, message);
    }

    private static String name(String field, String label, String value, int limit) {
        String text = required(field, label, value, limit);
        if (!SignupText.hasLetterOrDigit(text)) throw invalid(field, label + " must contain a letter or a digit.");
        return text;
    }

    private static String required(String field, String label, String value, int limit) {
        String text = limited(field, label, value, limit);
        if (text == null) throw invalid(field, label + " is required.");
        return text;
    }

    /** The normalised text, or null when it is blank. */
    private static String limited(String field, String label, String value, int limit) {
        if (value == null) return null;
        // Normalising a very long text is slow, and no useful one shrinks this much.
        boolean endless = value.length() > 10 * limit;
        if (!endless && SignupText.hasForbiddenCharacter(value)) {
            throw invalid(field, label + " contains a line break or an invisible character.");
        }
        String text = endless ? value : SignupText.normalized(value);
        if (text.length() > limit) throw invalid(field, label + " can have at most " + limit + " characters.");
        return text.isEmpty() ? null : text;
    }

    private static String color(String field, String value) {
        if (value == null || value.isBlank()) return null;
        String color = value.strip();
        if (!COLOR.matcher(color).matches()) throw invalid(field, "Enter the color as a hex value such as #ffdd00.");
        return color;
    }

    private static SignupRejectedException invalid(String field, String message) {
        return new SignupRejectedException(Reason.INVALID, field, message);
    }

    private static SignupRejectedException closed() {
        return new SignupRejectedException(Reason.CLOSED, null, "Signups are closed.");
    }
}
