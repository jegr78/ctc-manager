package org.ctc.live;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.springframework.stereotype.Component;

/**
 * The drivers who may race a leg: its lineup drivers, plus the season drivers of a pairing team without lineup rows. The drivers of a
 * successor race for the team it replaced.
 */
@Component
@RequiredArgsConstructor
public class LiveCandidates {

    private final RaceLineupRepository lineups;
    private final SeasonDriverRepository seasonDrivers;

    public record Candidate(Driver driver, Team team, String psnId) {
    }

    /** The candidates ordered by PSN ID, each with the team it races for on this leg. */
    public List<Candidate> of(Race race) {
        var legLineups = lineups.findByRaceId(race.getId());
        var byDriver = new LinkedHashMap<UUID, Candidate>();
        legLineups.forEach(lineup -> byDriver.putIfAbsent(lineup.getDriver().getId(),
                new Candidate(lineup.getDriver(), lineup.getTeam(), lineup.shownPsnId())));
        var teamsWithoutLineup = new HashSet<UUID>();
        for (var team : new Team[]{race.getHomeTeam(), race.getAwayTeam()}) {
            if (team != null && legLineups.stream().noneMatch(lineup -> belongsTo(lineup.getTeam(), team.getId())))
                teamsWithoutLineup.add(team.getId());
        }
        if (!teamsWithoutLineup.isEmpty() && race.getMatchday() != null) {
            seasonDrivers.findBySeasonId(race.getMatchday().getSeason().getId()).stream()
                    .forEach(sd -> LineupTargetRules.fieldedAs(race, sd.getTeam())
                            .filter(team -> teamsWithoutLineup.stream().anyMatch(teamId -> belongsTo(team, teamId)))
                            .ifPresent(team -> byDriver.putIfAbsent(sd.getDriver().getId(), new Candidate(sd.getDriver(), team, sd.getDriver().getPsnId()))));
        }
        return byDriver.values().stream()
                .sorted(Comparator.comparing(candidate -> candidate.psnId().toLowerCase(Locale.ROOT)))
                .toList();
    }

    static boolean belongsTo(Team team, UUID teamId) {
        return team.getId().equals(teamId) || team.getParentTeam() != null && team.getParentTeam().getId().equals(teamId);
    }
}
