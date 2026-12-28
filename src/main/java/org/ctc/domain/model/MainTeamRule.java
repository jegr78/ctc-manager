package org.ctc.domain.model;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.ctc.domain.exception.BusinessRuleException;

/**
 * In a season a community enters either its main team or only sub-teams. Once sub-teams take part, the main team is only
 * registered, without a place in a phase, and never plays against them. A replaced team no longer counts as entered.
 */
public final class MainTeamRule {

    public static final String EITHER_OR = "In a season a community enters either its main team or only sub-teams.";

    private MainTeamRule() {
    }

    /** Whether one team is the parent of the other. */
    public static boolean related(Team first, Team second) {
        return mainOf(first, second) != null;
    }

    /** The one of the two teams that is the parent of the other, or null. */
    public static Team mainOf(Team first, Team second) {
        return isParent(first, second) ? first : isParent(second, first) ? second : null;
    }

    /** The active sub-teams of a team in the season. */
    public static List<Team> subTeams(Season season, Team team) {
        return season.getActiveTeams().stream().filter(entered -> isParent(team, entered)).toList();
    }

    /** Whether sub-teams of the team take part in the season while it holds no phase place itself; a replaced team stays usable. */
    public static boolean isOnlyRegistered(Season season, Team team, Collection<Team> holders) {
        return !isReplaced(season, team) && holders.stream().noneMatch(holder -> holder.getId().equals(team.getId()))
                && !subTeams(season, team).isEmpty();
    }

    /** Why the team cannot be named in a new pairing or seed, or null. */
    public static String namingRejection(Season season, Team team, Collection<Team> holders) {
        if (team == null || !isOnlyRegistered(season, team, holders)) return null;
        return team.getShortName() + " cannot play in " + season.title() + ", because its community takes part with "
                + subTeams(season, team).stream().map(Team::getShortName).collect(Collectors.joining(", ")) + ". " + EITHER_OR;
    }

    /** Why the two teams cannot play against each other, or null. A side counts with all teams of its replacement. */
    public static String pairingRejection(Season season, Team first, Team second) {
        if (first == null || second == null || areSisters(first, second)) return null;
        for (var one : succession(season, first)) {
            for (var other : succession(season, second)) {
                if (!related(one, other)) continue;
                boolean firstIsMain = isParent(one, other);
                return first.getShortName() + " and " + second.getShortName() + " cannot play against each other, because "
                        + (firstIsMain ? other : one).getShortName() + " is a sub-team of " + (firstIsMain ? one : other).getShortName() + ".";
            }
        }
        return null;
    }

    /** Whether the pairing would be one of {@code team} and {@code parent}, if they belonged together. */
    public static boolean pairs(Season season, Team first, Team second, Team team, Team parent) {
        var one = succession(season, first);
        var other = succession(season, second);
        return one.contains(team) && other.contains(parent) || one.contains(parent) && other.contains(team);
    }

    /** Refuses a phase place for a team while its main team or a sub-team is among the other holders of a place in the season. */
    public static void requirePlace(Season season, Team team, Collection<Team> holders) {
        holders.stream().filter(holder -> related(team, holder) && !isReplaced(season, holder)).findFirst().ifPresent(holder -> {
            throw new BusinessRuleException(team.getShortName() + " cannot get a place in " + season.title() + ", because its "
                    + (isParent(holder, team) ? "main team " : "sub-team ") + holder.getShortName() + " already takes part. " + EITHER_OR);
        });
    }

    public static boolean isReplaced(Season season, Team team) {
        return season.findSeasonTeam(team).filter(SeasonTeam::isReplaced).isPresent();
    }

    /** Whether the match of two teams still waits for a result; the match behind a playoff race follows its matchup. */
    public static boolean isOpen(Match match) {
        return !match.isBye() && match.getHomeTeam() != null && match.getAwayTeam() != null && match.getWalkoverTeam() == null
                && match.getHomeScore() == null && match.getAwayScore() == null && match.playoffMatchup() == null;
    }

    public static boolean isOpen(PlayoffMatchup matchup) {
        return !matchup.isBye() && matchup.isReady() && matchup.getWalkoverTeam() == null && !matchup.isSettled();
    }

    /** Sisters may meet, even when one of them replaced the main team. */
    private static boolean areSisters(Team first, Team second) {
        return first.isSubTeam() && second.isSubTeam() && first.getParentTeam().getId().equals(second.getParentTeam().getId());
    }

    private static boolean isParent(Team parent, Team team) {
        return team.getParentTeam() != null && team.getParentTeam().getId().equals(parent.getId());
    }

    /** The team with every team that it replaced or that took over from it in the season. */
    private static Set<Team> succession(Season season, Team team) {
        var teams = new LinkedHashSet<Team>();
        teams.add(team);
        teams.addAll(season.successors(team));
        season.getSeasonTeams().stream().map(SeasonTeam::getTeam).filter(replaced -> season.successors(replaced).stream().anyMatch(teams::contains))
                .toList().forEach(teams::add);
        return teams;
    }
}
