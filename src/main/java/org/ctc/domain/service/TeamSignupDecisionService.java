package org.ctc.domain.service;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.SignupReviewForm;
import org.ctc.admin.dto.SignupTeamOptions;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Approves, rejects, reopens and deletes team signups. Every decision locks the season first and then the signup. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamSignupDecisionService {

    /** The answer to "New team" when a matching team exists that the owner has not seen yet. */
    public static final String OVERLOOKED_MATCH = "A known team has this name or short name. Choose it, or choose \"New team\" again.";

    private final TeamSignupRepository signups;
    private final TeamSignupService signupService;
    private final SeasonRepository seasons;
    private final SeasonTeamRepository seasonTeams;
    private final TeamRepository teams;
    private final SeasonManagementService seasonManagement;
    private final TeamManagementService teamManagement;
    private final FileStorageService files;
    private final Clock clock;

    /** The signups with one status, the open ones in the order they came and decided ones with the latest first. */
    public record SignupGroup(String title, List<TeamSignup> signups) {}

    /** The signups of one season, or of all seasons for null. */
    @Transactional(readOnly = true)
    public List<SignupGroup> groups(UUID seasonId) {
        var all = seasonId == null ? signups.findAllByOrderBySubmittedAtAscIdAsc() : signups.findBySeasonIdOrderBySubmittedAtAscIdAsc(seasonId);
        var latestDecision = Comparator.comparing(TeamSignup::getDecidedAt, Comparator.nullsFirst(Comparator.naturalOrder())).reversed();
        return List.of(new SignupGroup("Open", withStatus(all, SignupStatus.OPEN)),
                new SignupGroup("Approved", withStatus(all, SignupStatus.APPROVED).stream().sorted(latestDecision).toList()),
                new SignupGroup("Rejected", withStatus(all, SignupStatus.REJECTED).stream().sorted(latestDecision).toList()));
    }

    private static List<TeamSignup> withStatus(List<TeamSignup> all, SignupStatus status) {
        return all.stream().filter(signup -> signup.getStatus() == status).toList();
    }

    @Transactional(readOnly = true)
    public TeamSignup find(UUID id) {
        return signups.findById(id).orElseThrow(() -> new EntityNotFoundException("TeamSignup", id));
    }

    @Transactional(readOnly = true)
    public long openCount() {
        return signups.countByStatus(SignupStatus.OPEN);
    }

    /** Whether the signup came with a logo whose file is still there. */
    public boolean hasLogo(TeamSignup signup) {
        return files.exists(signup.getLogoUrl());
    }

    /** The choices of the review page: every team with this name or short name, parent teams first, and all others. */
    @Transactional(readOnly = true)
    public SignupTeamOptions teamOptions(String name, String shortName) {
        var all = teams.findAll();
        return SignupTeamOptions.of(matches(all, name, shortName), all);
    }

    private static List<Team> matches(List<Team> all, String name, String shortName) {
        String nameKey = key(name);
        String shortNameKey = key(shortName);
        return all.stream().filter(team -> nameKey.equals(key(team.getName())) || shortNameKey.equals(key(team.getShortName())))
                .sorted(Comparator.comparing(Team::isSubTeam).thenComparing(Team::getShortName).thenComparing(Team::getName)).toList();
    }

    private static String key(String text) {
        return text == null ? "" : SignupText.key(SignupText.normalized(text));
    }

    /**
     * Stores the corrections, creates or reuses the team and puts it with its people into the season.
     *
     * @throws BusinessRuleException when the signup is decided already or the form is incomplete; nothing changes then
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SeasonTeam approve(UUID id, SignupReviewForm form) {
        var signup = openForUpdate(id);
        correct(signup, form);
        boolean isNew = SignupReviewForm.NEW_TEAM.equals(form.getTeamChoice());
        if (isNew && form.overlooksMatch(teamOptions(signup.getName(), signup.getShortName()))) {
            throw new SignupRejectedException(Reason.OVERLOOKED_MATCH, "teamChoice", OVERLOOKED_MATCH);
        }
        var team = isNew ? create(signup, form.getParentTeamId()) : known(form.getTeamChoice());

        UUID seasonId = signup.getSeason().getId();
        // Locked before its first read, so that a list of people saved meanwhile is seen.
        seasonTeams.findIdBySeasonIdAndTeamId(seasonId, team.getId()).flatMap(seasonTeams::findByIdForUpdate)
                .filter(SeasonTeam::isReplaced).ifPresent(TeamSignupDecisionService::refuseReplaced);
        seasonManagement.addTeamToSeason(seasonId, team.getId());
        seasonManagement.ensureRegularPhasePlace(seasonId, team.getId());
        var place = seasonTeams.findBySeasonIdAndTeamId(seasonId, team.getId())
                .orElseThrow(() -> new EntityNotFoundException("SeasonTeam", team.getId()));
        var people = withExisting(place, signup.getPeople());
        if (people.size() > SeasonTeam.MAX_PEOPLE) {
            throw new BusinessRuleException("A team can have at most " + SeasonTeam.MAX_PEOPLE + " people. Shorten the list on the season page first.");
        }
        seasonManagement.savePeople(place.getId(), people);
        if (!isNew) overrideLook(place, signup, form);

        signup.setStatus(SignupStatus.APPROVED);
        signup.setDecidedAt(clock.instant());
        signup.setSeasonTeam(place);
        log.info("Approved team signup {} as season team {}", id, place.getId());
        return place;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void reject(UUID id, String reason) {
        var signup = openForUpdate(id);
        signup.setInternalReason(reason(reason));
        signup.setStatus(SignupStatus.REJECTED);
        signup.setDecidedAt(clock.instant());
        log.info("Rejected team signup {}", id);
    }

    /** Sets a rejected signup back to open, unless the same team has signed up again meanwhile. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void reopen(UUID id) {
        var signup = rejectedForUpdate(id, "Only a rejected signup can be reopened.");
        signupService.requireAccepted(signup, signup.getSeason().getId());
        signup.setStatus(SignupStatus.OPEN);
        signup.setDecidedAt(null);
        signup.setInternalReason(null);
        log.info("Reopened team signup {}", id);
    }

    /** Removes a rejected signup with its people and logo. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(UUID id) {
        signups.delete(rejectedForUpdate(id, "Only a rejected signup can be deleted."));
        log.info("Deleted team signup {}", id);
    }

    private TeamSignup openForUpdate(UUID id) {
        var signup = forUpdate(id);
        switch (signup.getStatus()) {
            case APPROVED -> throw new BusinessRuleException("This signup is already approved.");
            case REJECTED -> throw new BusinessRuleException("This signup is already rejected.");
            case OPEN -> { }
        }
        return signup;
    }

    private TeamSignup rejectedForUpdate(UUID id, String refusal) {
        var signup = forUpdate(id);
        if (signup.getStatus() != SignupStatus.REJECTED) throw new BusinessRuleException(refusal);
        return signup;
    }

    private TeamSignup forUpdate(UUID id) {
        return signups.findSeasonId(id).flatMap(seasons::findByIdForUpdate).flatMap(season -> signups.findByIdForUpdate(id))
                .orElseThrow(() -> new EntityNotFoundException("TeamSignup", id));
    }

    private static void correct(TeamSignup signup, SignupReviewForm form) {
        signup.setName(SignupText.requiredName("name", "Team name", form.getName(), TeamSignup.MAX_NAME));
        signup.setShortName(SignupText.requiredName("shortName", "Short name", form.getShortName(), TeamSignup.MAX_SHORT_NAME));
        signup.setPrimaryColor(SignupText.color("primaryColor", form.getPrimaryColor()));
        signup.setSecondaryColor(SignupText.color("secondaryColor", form.getSecondaryColor()));
        signup.setAccentColor(SignupText.color("accentColor", form.getAccentColor()));
        correctPeople(signup.getPeople(), form.getPeople());
    }

    private static void correctPeople(List<TeamSignupPerson> people, List<SignupReviewForm.Person> entered) {
        if (entered.size() != people.size()) {
            throw new BusinessRuleException("The people on this page do not match the signup. Reload the page and try again.");
        }
        for (int index = 0; index < entered.size(); index++) correctPerson(people.get(index), entered.get(index), index);
        if (people.stream().allMatch(person -> person.getDiscordUserId() == null)) {
            throw SignupText.invalid("people", "Enter the Discord user ID of at least one person.");
        }
    }

    private static void correctPerson(TeamSignupPerson person, SignupReviewForm.Person input, int index) {
        String field = "people[" + index + "].";
        String who = "person " + (index + 1);
        if (input.getRole() == null) throw SignupText.invalid(field + "role", "Choose a role for " + who + ".");
        person.setRole(input.getRole());
        person.setName(SignupText.requiredName(field + "name", "Name of " + who, input.getName(), TeamSignupPerson.MAX_NAME));
        person.setDiscordName(SignupText.optional(field + "discordName", "Discord name of " + who, input.getDiscordName(), TeamSignupPerson.MAX_NAME));
        person.setDiscordUserId(SignupText.discordUserId(field + "discordUserId", who, input.getDiscordUserId()));
    }

    private Team create(TeamSignup signup, UUID parentId) {
        UUID id = parentId == null ? null
                : teamManagement.addSubTeam(parent(parentId).getId(), signup.getName(), signup.getShortName()).getId();
        var team = teamManagement.save(id, signup.getName(), signup.getShortName(),
                signup.getPrimaryColor(), signup.getSecondaryColor(), signup.getAccentColor(), null);
        if (hasLogo(signup)) team.setLogoUrl(copyLogo(signup, "teams", team.getId()));
        return team;
    }

    private Team parent(UUID id) {
        return teams.findById(id).filter(team -> !team.isSubTeam())
                .orElseThrow(() -> SignupText.invalid("parentTeamId", "This team cannot be a parent team. Choose another one."));
    }

    private Team known(String choice) {
        if (choice == null || choice.isBlank()) throw SignupText.invalid("teamChoice", "Choose a team or \"New team\".");
        try {
            return teams.findById(UUID.fromString(choice)).orElseThrow(TeamSignupDecisionService::unknownTeam);
        } catch (IllegalArgumentException noId) {
            throw unknownTeam();
        }
    }

    private static BusinessRuleException unknownTeam() {
        return SignupText.invalid("teamChoice", "This team no longer exists. Choose another one.");
    }

    private static void refuseReplaced(SeasonTeam place) {
        throw SignupText.invalid("teamChoice", place.getTeam().getShortName() + " was replaced by "
                + place.getActiveSeasonTeam().getTeam().getShortName() + " in this season.");
    }

    private void overrideLook(SeasonTeam place, TeamSignup signup, SignupReviewForm form) {
        if (form.isUseColors()) {
            if (signup.getPrimaryColor() != null) place.setPrimaryColor(signup.getPrimaryColor());
            if (signup.getSecondaryColor() != null) place.setSecondaryColor(signup.getSecondaryColor());
            if (signup.getAccentColor() != null) place.setAccentColor(signup.getAccentColor());
        }
        if (form.isUseLogo() && hasLogo(signup)) {
            String previousUrl = place.getLogoUrl();
            place.setLogoUrl(copyLogo(signup, "season-teams", place.getId()));
            files.deleteAfterCommit(previousUrl);
        }
    }

    private String copyLogo(TeamSignup signup, String folder, UUID ownerId) {
        try {
            return files.copy(signup.getLogoUrl(), folder, ownerId, "logo.png");
        } catch (IOException failure) {
            log.error("The logo of team signup {} could not be copied", signup.getId(), failure);
            throw new BusinessRuleException("The logo could not be copied. Try again.");
        }
    }

    /** The people the team has in the season, followed by the new ones; a known person only gains a missing user ID. */
    private static List<PersonInput> withExisting(SeasonTeam place, List<TeamSignupPerson> added) {
        var result = place.getPeople().stream()
                .map(person -> new PersonInput(person.getId(), person.getRole(), person.getName(), person.getDiscordUserId()))
                .collect(Collectors.toCollection(ArrayList::new));
        int existing = result.size();
        for (var person : added) {
            int match = IntStream.range(0, existing).filter(index -> isSame(result.get(index), person)).findFirst().orElse(-1);
            if (match < 0) {
                result.add(new PersonInput(null, person.getRole(), person.getName(), person.getDiscordUserId()));
            } else if (result.get(match).discordUserId() == null) {
                var known = result.get(match);
                result.set(match, new PersonInput(known.id(), known.role(), known.name(), person.getDiscordUserId()));
            }
        }
        return result;
    }

    private static boolean isSame(PersonInput known, TeamSignupPerson person) {
        if (known.role() != person.getRole()) return false;
        if (known.discordUserId() != null && person.getDiscordUserId() != null) return known.discordUserId().equals(person.getDiscordUserId());
        return SignupText.key(known.name()).equals(SignupText.key(person.getName()));
    }

    private static String reason(String value) {
        if (value == null || value.isBlank()) return null;
        String reason = value.replace("\r\n", "\n").strip();
        if (reason.length() > TeamSignup.MAX_REASON) {
            throw SignupText.invalid("reason", "The reason can have at most " + TeamSignup.MAX_REASON + " characters.");
        }
        return reason;
    }
}
