package org.ctc.domain.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.MainTeamRule;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the group of matches and races and offers the teams that may play on a matchday. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MatchGroupService {

    private final PhaseTeamRepository phaseTeamRepository;

    /** A team for a pairing form; {@code groupId} and {@code groupName} are null outside a group. */
    public record TeamChoice(UUID id, String label, UUID groupId, String groupName) {
        static TeamChoice of(Team team, SeasonPhaseGroup group) {
            return new TeamChoice(team.getId(), team.getShortName() + " — " + team.getName()
                    + (group == null ? "" : " (" + group.getName() + ")"),
                    group == null ? null : group.getId(), group == null ? null : group.getName());
        }
    }

    public PhaseGroups of(SeasonPhase phase) {
        return PhaseGroups.of(phase, phaseTeamRepository.findByPhaseId(phase.getId()));
    }

    public SeasonPhaseGroup groupOf(Match match) {
        return of(match.getMatchday().getPhase()).of(match);
    }

    public SeasonPhaseGroup groupOf(Race race) {
        return of(race.getMatchday().getPhase()).of(race);
    }

    public String rejection(Matchday matchday, Team home, Team away) {
        return of(matchday.getPhase()).rejection(matchday, home, away);
    }

    /** Why the teams cannot form a new pairing in the season, or null; {@code away} is null for a bye. */
    public String pairingRejection(Season season, Team home, Team away) {
        var family = MainTeamRule.pairingRejection(season, home, away);
        if (family != null) return family;
        var holders = holders(season);
        var rejection = MainTeamRule.namingRejection(season, home, holders);
        return rejection != null ? rejection : MainTeamRule.namingRejection(season, away, holders);
    }

    private List<Team> holders(Season season) {
        return phaseTeamRepository.findByPhaseSeasonId(season.getId()).stream().map(PhaseTeam::getTeam).toList();
    }

    /** Group names by match ID; matches without a group are absent. */
    public Map<UUID, String> matchGroupNames(Collection<Match> matches) {
        var phases = new HashMap<UUID, PhaseGroups>();
        var names = new HashMap<UUID, String>();
        for (var match : matches) {
            var group = cached(phases, match.getMatchday().getPhase()).of(match);
            if (group != null) names.put(match.getId(), group.getName());
        }
        return names;
    }

    /** Group names by race ID; races without a group are absent. */
    public Map<UUID, String> raceGroupNames(Collection<Race> races) {
        var phases = new HashMap<UUID, PhaseGroups>();
        var names = new HashMap<UUID, String>();
        for (var race : races) {
            var group = cached(phases, race.getMatchday().getPhase()).of(race);
            if (group != null) names.put(race.getId(), group.getName());
        }
        return names;
    }

    private PhaseGroups cached(Map<UUID, PhaseGroups> phases, SeasonPhase phase) {
        return phases.computeIfAbsent(phase.getId(), id -> of(phase));
    }

    /**
     * The teams with a place in the matchday's phase and those they replaced, by group and name. A phase without
     * a roster offers every team of the season, except a main team that is only registered.
     */
    public List<TeamChoice> teamChoices(Matchday matchday) {
        var phase = matchday.getPhase();
        var season = matchday.getSeason();
        var places = phaseTeamRepository.findByPhaseId(phase.getId());
        if (places.isEmpty()) {
            var holders = holders(season);
            return season.getTeams().stream().filter(team -> !MainTeamRule.isOnlyRegistered(season, team, holders)).map(team -> TeamChoice.of(team, null)).toList();
        }
        var groups = PhaseGroups.of(phase, places);
        var placed = new HashSet<UUID>();
        places.stream().map(PhaseTeam::getTeam).map(Team::getId).forEach(placed::add);
        var replaced = season.getSeasonTeams().stream().filter(SeasonTeam::isReplaced).map(SeasonTeam::getTeam)
                .filter(team -> placed.contains(season.activeTeam(team).getId()) && !placed.contains(team.getId()));
        return Stream.concat(places.stream().map(PhaseTeam::getTeam), replaced)
                .filter(team -> matchday.getGroup() == null || groups.of(team) != null
                        && groups.of(team).getId().equals(matchday.getGroup().getId()))
                .sorted(Comparator.comparing((Team team) -> groups.of(team) == null ? Integer.MAX_VALUE : groups.of(team).getSortIndex())
                        .thenComparing(Team::getShortName))
                .map(team -> TeamChoice.of(team, groups.of(team)))
                .toList();
    }
}
