package org.ctc.admin.service;

import static org.ctc.admin.dto.DataAuditFinding.Category.LINEUPS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.UNDETERMINABLE;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupSubmissionRevision;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.LineupWindowEvent;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.LineupSubmissionRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.LineupWindowEventRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reports lineup overlaps within an organisation, drivers of several organisations in a season, rows of teams outside their race, former drivers in open lineups and inconsistent lineup submission history without repairing them. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LineupIntegrityAuditService {
    private final RaceLineupRepository lineups;
    private final LineupSubmissionRepository submissions;
    private final LineupSubmissionRevisionRepository revisions;
    private final LineupWindowEventRepository windows;
    private final SeasonRepository seasons;
    private final SeasonDriverRepository registrations;
    private final DriverOrganisationRule organisations;

    public List<DataAuditFinding> inspect() {
        var findings = new ArrayList<DataAuditFinding>();
        overlaps(findings);
        severalOrganisations(findings);
        teamsOutsideTheRace(findings);
        formerDrivers(findings);
        history(findings);
        return findings;
    }

    private void overlaps(List<DataAuditFinding> findings) {
        var byMatchdayDriver = new TreeMap<String, Map<UUID, Team>>();
        var labels = new LinkedHashMap<String, String>();
        for (RaceLineup row : lineups.findAllForBackup()) {
            var day = row.getRace().getMatchday();
            if (day == null) continue;
            String key = day.getId() + ":" + row.getDriver().getId();
            byMatchdayDriver.computeIfAbsent(key, ignored -> new LinkedHashMap<>()).putIfAbsent(row.getTeam().getId(), row.getTeam());
            labels.putIfAbsent(key, row.getDriver().getPsnId() + " on matchday " + day.getLabel() + " (" + day.getId() + ")");
        }
        for (var entry : byMatchdayDriver.entrySet()) {
            var byOrganisation = entry.getValue().values().stream().collect(Collectors.groupingBy(team -> team.getParentOrSelf().getId()));
            for (var teams : byOrganisation.values()) {
                if (teams.size() < 2) continue;
                String names = teams.stream().map(Team::getShortName).sorted().collect(Collectors.joining(", "));
                findings.add(new DataAuditFinding(LINEUPS, AMBIGUOUS, "Driver " + labels.get(entry.getKey()),
                        "The driver fields for several teams of one organisation on this matchday: " + names + ".",
                        "Review the race lineups of this matchday and keep the driver in one team's lineup. Results are not changed automatically."));
            }
        }
    }

    private void severalOrganisations(List<DataAuditFinding> findings) {
        for (var season : seasons.findAll().stream().sorted(Season.CHRONOLOGICAL).toList()) {
            for (var violation : organisations.violations(season)) {
                String names = violation.teams().stream().map(Team::getShortName).collect(Collectors.joining(", "));
                findings.add(new DataAuditFinding(LINEUPS, AMBIGUOUS, "Driver " + violation.driver().getPsnId() + " in " + season.title(),
                        "The driver has results for several organisations in this season, guest starts not counted: " + names + ".",
                        "Open the race lineup of the races for one of these teams. Enter the driver there as a guest start, or correct "
                                + "a wrong team. Reopen a decided playoff matchup first. Results are not changed automatically."));
            }
        }
    }

    private void teamsOutsideTheRace(List<DataAuditFinding> findings) {
        for (RaceLineup row : lineups.findAllForBackup()) {
            var race = row.getRace();
            if (LineupTargetRules.competes(race, row.getTeam()) || race.getResults().stream()
                    .noneMatch(result -> result.getDriver().getId().equals(row.getDriver().getId()))) continue;
            findings.add(new DataAuditFinding(LINEUPS, AMBIGUOUS,
                    "Driver " + row.getDriver().getPsnId() + " in race " + race.getId(),
                    "The driver is stored for " + row.getTeam().getShortName() + ", which does not take part in this race. "
                            + "His points count for the away team.",
                    "Open the race lineup editor and select the driver for the team he raced for. Results are not changed automatically."));
        }
    }

    private void formerDrivers(List<DataAuditFinding> findings) {
        for (var season : seasons.findAll().stream().sorted(Season.CHRONOLOGICAL).toList()) {
            for (var registration : registrations.findBySeasonId(season.getId())) {
                if (registration.isInRoster()) continue;
                var driver = registration.getDriver();
                String matchdays = organisations.openStarts(season, driver.getId(), registration.getTeam()).stream()
                        .map(row -> row.getRace().getMatchday())
                        .sorted(Comparator.comparing(Matchday::getSortIndex))
                        .map(Matchday::getLabelWithGroup).distinct()
                        .collect(Collectors.joining(", "));
                if (matchdays.isEmpty()) continue;
                findings.add(new DataAuditFinding(LINEUPS, AMBIGUOUS, "Driver " + driver.getPsnId() + " in " + season.title(),
                        "Driver " + driver.getPsnId() + " left the roster of " + registration.getTeam().getShortName()
                                + " but is in its lineup for " + matchdays + ".",
                        "Bring the driver back on the driver page or take the driver out of the lineup."));
            }
        }
    }

    private void history(List<DataAuditFinding> findings) {
        var bySubmission = revisions.findAllForBackup().stream()
                .collect(Collectors.groupingBy(revision -> revision.getSubmission().getId()));
        for (var submission : submissions.findAllForBackup()) {
            var race = submission.getRace();
            String subject = "Lineup submission " + submission.getId();
            var numbers = new TreeSet<Integer>();
            for (LineupSubmissionRevision revision : bySubmission.getOrDefault(submission.getId(), List.of())) {
                numbers.add(revision.getRevisionNumber());
                try {
                    LineupPayload.fromJson(revision.getPayload());
                } catch (IllegalArgumentException invalid) {
                    findings.add(new DataAuditFinding(LINEUPS, UNDETERMINABLE, subject,
                            "Revision " + revision.getRevisionNumber() + " has an unreadable lineup.", "Keep the stored revision; record a management correction instead."));
                }
            }
            if (numbers.size() != submission.getLatestRevisionNumber() || !numbers.isEmpty() && numbers.last() != submission.getLatestRevisionNumber()) {
                findings.add(new DataAuditFinding(LINEUPS, UNDETERMINABLE, subject,
                        "Revisions do not number 1 to the latest revision " + submission.getLatestRevisionNumber() + ".",
                        "Restore the complete history from a backup; do not renumber revisions."));
            }
            boolean participant = race.getHomeTeam() != null && race.getHomeTeam().getId().equals(submission.getTeam().getId())
                    || race.getAwayTeam() != null && race.getAwayTeam().getId().equals(submission.getTeam().getId());
            if (!participant) {
                findings.add(new DataAuditFinding(LINEUPS, AMBIGUOUS, subject,
                        "Team " + submission.getTeam().getShortName() + " no longer plays race " + race.getId() + ".",
                        "Review the pairing; the submission stays as history and cannot be applied."));
            }
        }
        var byRace = windows.findAllForBackup().stream().collect(Collectors.groupingBy(event -> event.getRace().getId()));
        for (var entry : byRace.entrySet()) {
            var sequence = entry.getValue().stream().map(LineupWindowEvent::getSequenceNumber).sorted(Comparator.naturalOrder()).toList();
            for (int i = 0; i < sequence.size(); i++) {
                if (sequence.get(i) != i + 1) {
                    findings.add(new DataAuditFinding(LINEUPS, UNDETERMINABLE, "Race " + entry.getKey(),
                            "Lineup window decisions do not number 1 to " + sequence.size() + ".", "Restore the complete history from a backup."));
                    break;
                }
            }
        }
    }
}
