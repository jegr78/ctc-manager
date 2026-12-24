package org.ctc.domain.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;

/** The groups of one phase by team. A match belongs to the group of its teams; a replaced team counts as its successor. */
public final class PhaseGroups {

    private final Season season;
    private final Map<UUID, SeasonPhaseGroup> byTeam;

    private PhaseGroups(Season season, Map<UUID, SeasonPhaseGroup> byTeam) {
        this.season = season;
        this.byTeam = byTeam;
    }

    public static PhaseGroups of(SeasonPhase phase, Collection<PhaseTeam> places) {
        var byTeam = new HashMap<UUID, SeasonPhaseGroup>();
        for (var place : places) {
            if (place.getGroup() != null) byTeam.put(place.getTeam().getId(), place.getGroup());
        }
        return new PhaseGroups(phase.getSeason(), byTeam);
    }

    public SeasonPhaseGroup of(Team team) {
        if (team == null || byTeam.isEmpty()) return null;
        var own = byTeam.get(season.activeTeam(team).getId());
        return own != null ? own : byTeam.get(team.getId());
    }

    public SeasonPhaseGroup of(Match match) {
        return of(match.getMatchday(), match.getHomeTeam(), match.getAwayTeam());
    }

    public SeasonPhaseGroup of(Race race) {
        return of(race.getMatchday(), race.getHomeTeam(), race.getAwayTeam());
    }

    /** The home team's group, else the away team's, else that of a matchday which belongs to one group. */
    private SeasonPhaseGroup of(Matchday matchday, Team home, Team away) {
        var group = of(home);
        if (group == null) group = of(away);
        return group != null ? group : matchday.getGroup();
    }

    public boolean contains(Match match, UUID groupId) {
        return isGroup(of(match), groupId);
    }

    public boolean contains(Race race, UUID groupId) {
        return isGroup(of(race), groupId);
    }

    /** Why the two teams cannot meet, or null. A team without a place or an unknown opponent decides nothing. */
    public String rejection(Matchday matchday, Team home, Team away) {
        var homeGroup = of(home);
        var awayGroup = of(away);
        if (homeGroup != null && awayGroup != null && !homeGroup.getId().equals(awayGroup.getId())) {
            return home.getShortName() + " plays in " + homeGroup.getName() + " and " + away.getShortName() + " in "
                    + awayGroup.getName() + ". A match needs two teams of one group";
        }
        var group = homeGroup != null ? homeGroup : awayGroup;
        if (group != null && matchday.getGroup() != null && !matchday.getGroup().getId().equals(group.getId())) {
            return "This matchday belongs to " + matchday.getGroup().getName() + ", the teams play in " + group.getName();
        }
        return null;
    }

    private static boolean isGroup(SeasonPhaseGroup group, UUID groupId) {
        return group != null && Objects.equals(group.getId(), groupId);
    }
}
