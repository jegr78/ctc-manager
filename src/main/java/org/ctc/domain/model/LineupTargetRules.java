package org.ctc.domain.model;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/** Which (leg, team) pairs accept a lineup and which existing lineup rows belong to the fielding side. */
public final class LineupTargetRules {
    private LineupTargetRules() { }

    /** A scheduled, unfinished leg with two distinct participants, of which {@code team} is one. */
    public static boolean isOpenTarget(Race race, Team team) {
        if (race == null || team == null || team.getId() == null || race.getMatchday() == null || race.getMatchday().getSeason() == null) return false;
        var home = race.getHomeTeam();
        var away = race.getAwayTeam();
        if (home == null || away == null || home.getId() == null || home.getId().equals(away.getId()) || race.isBye()) return false;
        if (race.getMatch() == null && race.getPlayoffMatchup() == null) return false;
        if (race.getPlayoffMatchup() != null && race.getPlayoffMatchup().isBye()) return false;
        if (PickTargetRules.isFinished(race)) return false;
        return team.getId().equals(home.getId()) || team.getId().equals(away.getId());
    }

    /** A playoff leg may lose a participant again while the matchup that feeds it is reopened. */
    public static boolean hasBothParticipants(Race race) {
        return race.getHomeTeam() != null && race.getAwayTeam() != null;
    }

    public static boolean sameOrganisation(Team first, Team second) {
        return first != null && second != null && Objects.equals(first.getParentOrSelf().getId(), second.getParentOrSelf().getId());
    }

    /** Whether a driver fielded for {@code team} scores for one side of the race; a race without teams accepts any. */
    public static boolean competes(Race race, Team team) {
        if (race.getHomeTeam() == null && race.getAwayTeam() == null) return true;
        return scoresFor(team, race.getHomeTeam()) || scoresFor(team, race.getAwayTeam());
    }

    /**
     * The teams whose registered drivers a replaced side may field besides its own: every successor, with its parent when it is a
     * sub-team. Their rows name the side, whose results the last successor holds. Left out are teams of the opponent and a parent
     * whose organisation the opponent belongs to.
     */
    public static List<Team> successorTeams(Race race, Team side) {
        if (race.getMatchday() == null || race.getMatchday().getSeason() == null) return List.of();
        var opponents = Stream.of(race.getHomeTeam(), race.getAwayTeam())
                .filter(team -> team != null && !team.getId().equals(side.getId())).toList();
        var teams = new LinkedHashSet<Team>();
        for (var successor : race.getMatchday().getSeason().successors(side)) {
            var parent = successor.getParentOrSelf();
            if (opponents.stream().noneMatch(opponent -> opponent.getId().equals(successor.getId())
                    || sameOrganisation(opponent, successor) && !sameOrganisation(opponent, side))) teams.add(successor);
            if (!parent.getId().equals(side.getId()) && opponents.stream().noneMatch(opponent -> sameOrganisation(opponent, parent))) teams.add(parent);
        }
        return List.copyOf(teams);
    }

    /** The side a driver registered for {@code registered} is fielded for: that team itself, or the side it replaced. */
    public static Optional<Team> fieldedAs(Race race, Team registered) {
        if (competes(race, registered)) return Optional.of(registered);
        return Stream.of(race.getHomeTeam(), race.getAwayTeam())
                .filter(side -> side != null && successorTeams(race, side).stream().anyMatch(team -> team.getId().equals(registered.getId()))).findFirst();
    }

    /** Whether a lineup row belongs to this side; a sub-team racing its own parent counts for itself only. */
    public static boolean fieldedFor(Team fielded, Team side, Team opponent) {
        return scoresFor(fielded, side) && (fielded.getId().equals(side.getId()) || !fielded.getId().equals(opponent.getId()));
    }

    private static boolean scoresFor(Team fielded, Team side) {
        return side != null && (side.getId().equals(fielded.getId())
                || fielded.getParentTeam() != null && side.getId().equals(fielded.getParentTeam().getId()));
    }

    /** The bound team serves its own legs and those of its sub-teams. */
    public static boolean serves(UUID boundTeamId, Team team) {
        return boundTeamId != null && team != null
                && (boundTeamId.equals(team.getId()) || boundTeamId.equals(team.getParentOrSelf().getId()));
    }

    /**
     * Whether a stored lineup row belongs to the side the fielding team plays on. When both participants share one
     * organisation only rows of the exact team count; otherwise every row of the organisation does, because older rows
     * name a sister team.
     */
    public static boolean fieldingSide(RaceLineup row, Race race, Team fielding) {
        if (row.getTeam().getId().equals(fielding.getId())) return true;
        var opponent = race.getHomeTeam() != null && fielding.getId().equals(race.getHomeTeam().getId()) ? race.getAwayTeam() : race.getHomeTeam();
        return !sameOrganisation(opponent, fielding) && sameOrganisation(row.getTeam(), fielding);
    }
}
