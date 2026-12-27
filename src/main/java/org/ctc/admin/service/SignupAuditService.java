package org.ctc.admin.service;

import static org.ctc.admin.dto.DataAuditFinding.Category.TEAM_SIGNUPS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.UNDETERMINABLE;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SeasonTeamPerson;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamPersonRepository;
import org.ctc.domain.repository.TeamSignupPersonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.SignupText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reports signup settings, team signups and people of season teams that break a rule of their write path. It changes
 * nothing, and no finding names a person.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SignupAuditService {
    private static final String BLOCKS_RESTORE = " A backup with this record cannot be restored.";

    private final SeasonRepository seasons;
    private final TeamSignupRepository signups;
    private final TeamSignupPersonRepository signupPeople;
    private final SeasonTeamPersonRepository seasonTeamPeople;
    private final DiscordGlobalConfigRepository discordConfigs;
    private final FileStorageService files;
    private final Clock clock;

    public List<DataAuditFinding> inspect() {
        var findings = new ArrayList<DataAuditFinding>();
        auditSeasons(findings);
        auditChannel(findings);
        auditSignups(findings);
        auditSeasonTeams(findings);
        return findings;
    }

    private void auditSeasons(List<DataAuditFinding> findings) {
        var all = seasons.findAll();
        var now = clock.instant();
        var open = all.stream().filter(season -> season.acceptsSignups(now)).map(Season::getId).toList();
        if (open.size() > 1) {
            findings.add(new DataAuditFinding(TEAM_SIGNUPS, AMBIGUOUS, "Seasons " + open, "More than one season is open for team signups." + BLOCKS_RESTORE,
                    "Decide which season takes signups and close them in the others"));
        }
        for (var season : all) {
            if (!new SignupWindow(season.isSignupOpen(), season.getSignupClosesAt()).plausible()) {
                findings.add(new DataAuditFinding(TEAM_SIGNUPS, AMBIGUOUS, "Season " + season.getId(),
                        "The closing time of the team signups is not between " + SignupWindow.FIRST_YEAR + " and " + SignupWindow.LAST_YEAR + "." + BLOCKS_RESTORE,
                        "Correct the closing time on the season form"));
            }
        }
    }

    private void auditChannel(List<DataAuditFinding> findings) {
        for (var config : discordConfigs.findAll()) {
            if (config.getSignupChannelId() != null && !SignupText.isDiscordId(config.getSignupChannelId())) {
                findings.add(new DataAuditFinding(TEAM_SIGNUPS, AMBIGUOUS, "Discord settings", "The signups channel ID is invalid." + BLOCKS_RESTORE,
                        "Enter the ID of the channel in the Discord settings, or leave the field empty"));
            }
        }
    }

    private void auditSignups(List<DataAuditFinding> findings) {
        var people = signupPeople.findAllForBackup().stream().collect(Collectors.groupingBy(person -> person.getSignup().getId()));
        var openNames = new HashMap<String, UUID>();
        for (var signup : signups.findAllByOrderBySubmittedAtAscIdAsc()) {
            var ownPeople = people.getOrDefault(signup.getId(), List.of());
            String subject = "Team signup " + signup.getName() + " · " + signup.getId();
            var blocking = invalidValues(signup);
            blocking.addAll(invalidPeople(ownPeople, TeamSignup.MAX_PEOPLE, TeamSignupPerson::getSortIndex, person ->
                    SignupText.isName(person.getName(), TeamSignupPerson.MAX_NAME)
                    && (person.getDiscordName() == null || SignupText.isText(person.getDiscordName(), TeamSignupPerson.MAX_NAME))
                    && (person.getDiscordUserId() == null || SignupText.isDiscordId(person.getDiscordUserId()))));
            if (!blocking.isEmpty()) findings.add(finding(subject, "The signup ", blocking, BLOCKS_RESTORE, remedy(signup.getStatus())));
            var harmless = brokenState(signup, ownPeople);
            if (signup.getStatus() == SignupStatus.OPEN) harmless.addAll(duplicates(signup, openNames));
            if (!harmless.isEmpty()) findings.add(finding(subject, "The signup ", harmless, "", remedy(signup.getStatus())));
            if (TeamSignup.isOwnLogo(signup.getId(), signup.getLogoUrl()) && !files.exists(signup.getLogoUrl())) {
                findings.add(new DataAuditFinding(TEAM_SIGNUPS, UNDETERMINABLE, subject,
                        "The logo " + signup.getLogoUrl() + " is not stored. Backups leave this logo out.",
                        "Put the file back from an older backup, or upload a logo on the team page. A team that was approved with its logo has its own copy."));
            }
        }
    }

    private static DataAuditFinding finding(String subject, String who, List<String> problems, String effect, String correction) {
        return new DataAuditFinding(TEAM_SIGNUPS, AMBIGUOUS, subject, who + String.join("; it ", problems) + "." + effect, correction);
    }

    private static String remedy(SignupStatus status) {
        return switch (status) {
            case OPEN -> "Correct names, colors and Discord IDs while approving it. Anything else goes only by rejecting and deleting it.";
            case REJECTED -> "Delete it, or reopen it and correct names, colors and Discord IDs while approving it";
            case APPROVED -> "The app offers no correction for an approved signup";
        };
    }

    private static List<String> invalidValues(TeamSignup signup) {
        var problems = new ArrayList<String>();
        if (!SignupText.isName(signup.getName(), TeamSignup.MAX_NAME) || !SignupText.isName(signup.getShortName(), TeamSignup.MAX_SHORT_NAME)) {
            problems.add("has an invalid name or short name");
        }
        if (Stream.of(signup.getPrimaryColor(), signup.getSecondaryColor(), signup.getAccentColor()).filter(Objects::nonNull)
                .anyMatch(color -> !SignupText.isColor(color))) {
            problems.add("has an invalid color");
        }
        if (!SignupWindow.isPlausible(signup.getSubmittedAt())) problems.add("has an implausible submission time");
        if (signup.getDecidedAt() == null) {
            if (signup.getStatus() != SignupStatus.OPEN) problems.add("is decided but has no decision time");
        } else if (!SignupWindow.isPlausible(signup.getDecidedAt())) {
            problems.add("has an implausible decision time");
        }
        var place = signup.getSeasonTeam();
        if (place != null && !place.getSeason().getId().equals(signup.getSeason().getId())) problems.add("refers to a team of another season");
        return problems;
    }

    private static List<String> brokenState(TeamSignup signup, List<TeamSignupPerson> people) {
        var problems = new ArrayList<String>();
        var status = signup.getStatus();
        if (signup.getLogoUrl() != null && !TeamSignup.isOwnLogo(signup.getId(), signup.getLogoUrl())) {
            problems.add("has a logo outside its folder, which backups leave out");
        }
        if (status == SignupStatus.OPEN && signup.getDecidedAt() != null) problems.add("is open but has a decision time");
        if (status != SignupStatus.APPROVED && signup.getSeasonTeam() != null) problems.add("is not approved but has a season team");
        if (status == SignupStatus.APPROVED) {
            if (people.stream().allMatch(person -> person.getDiscordUserId() == null)) problems.add("is approved but has no linked person");
        } else if (people.stream().noneMatch(person -> person.getRole() == TeamRole.MANAGER)
                || people.stream().noneMatch(person -> person.getRole() == TeamRole.STEWARD)
                || people.stream().allMatch(person -> person.getDiscordName() == null)) {
            // An approval may change roles, so only the other signups must still have what the form asks for.
            problems.add("has no manager, no steward or no Discord name");
        }
        return problems;
    }

    private static List<String> duplicates(TeamSignup signup, Map<String, UUID> openNames) {
        var problems = new ArrayList<String>();
        for (String name : List.of("name/" + SignupText.key(signup.getName()), "short/" + SignupText.key(signup.getShortName()))) {
            var first = openNames.putIfAbsent(signup.getSeason().getId() + "/" + name, signup.getId());
            if (first != null && problems.isEmpty()) problems.add("has the name or short name of the open signup " + first);
        }
        return problems;
    }

    private void auditSeasonTeams(List<DataAuditFinding> findings) {
        seasonTeamPeople.findAllForBackup().stream().collect(Collectors.groupingBy(SeasonTeamPerson::getSeasonTeam)).forEach((place, people) -> {
            var problems = invalidPeople(people, SeasonTeam.MAX_PEOPLE, SeasonTeamPerson::getSortIndex, person ->
                    SignupText.isName(person.getName(), TeamSignupPerson.MAX_NAME)
                    && (person.getDiscordUserId() == null || SignupText.isDiscordId(person.getDiscordUserId())));
            String subject = "People of season team " + place.getTeam().getShortName() + " · " + place.getId();
            if (!problems.isEmpty()) {
                findings.add(finding(subject, "The list ", problems, BLOCKS_RESTORE, place.isReplaced() ? "The app offers no correction for a replaced team"
                        : "Correct the people in the team's dialog on the season page and save them"));
            }
            if (place.isReplaced()) {
                findings.add(finding(subject, "The list ", List.of("belongs to a replaced team, so the season page does not show it"), "",
                        "Enter these people in the dialog of the team that replaced it"));
            }
        });
    }

    private static <P> List<String> invalidPeople(List<P> people, int limit, ToIntFunction<P> position, Predicate<P> valid) {
        var problems = new ArrayList<String>();
        var positions = new HashSet<Integer>();
        if (people.stream().anyMatch(person -> !TeamSignupPerson.isPosition(position.applyAsInt(person), limit))) {
            problems.add("has a person on a position outside 0 to " + (limit - 1));
        }
        if (people.stream().anyMatch(person -> !positions.add(position.applyAsInt(person)))) problems.add("has people who share a position");
        if (!people.stream().allMatch(valid)) problems.add("has a person with an invalid name, Discord name or user ID");
        return problems;
    }
}
