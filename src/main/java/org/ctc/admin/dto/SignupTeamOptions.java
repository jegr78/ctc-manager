package org.ctc.admin.dto;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Team;

/** The teams a signup can be approved as: those with its name or short name, all others, and the possible parents of a new one. */
public record SignupTeamOptions(List<Option> matches, List<Option> others, List<Option> parents) {

    public record Option(UUID id, String label) {
        private static Option of(Team team) {
            String label = team.getShortName() + " · " + team.getName();
            return new Option(team.getId(), team.isSubTeam() ? label + " (sub-team of " + team.getParentTeam().getShortName() + ")" : label);
        }
    }

    public List<UUID> matchIds() {
        return matches.stream().map(Option::id).toList();
    }

    public static SignupTeamOptions of(List<Team> matches, List<Team> all) {
        var matching = matches.stream().map(Option::of).toList();
        var matchingIds = matching.stream().map(Option::id).toList();
        var sorted = inOrder(all);
        return new SignupTeamOptions(matching, sorted.stream().filter(team -> !matchingIds.contains(team.getId())).map(Option::of).toList(),
                sorted.stream().filter(Team::canBeParent).map(Option::of).toList());
    }

    public static List<Option> sorted(List<Team> teams) {
        return inOrder(teams).stream().map(Option::of).toList();
    }

    private static List<Team> inOrder(List<Team> teams) {
        return teams.stream().sorted(Comparator.comparing(Team::getShortName, String.CASE_INSENSITIVE_ORDER).thenComparing(Team::getName)).toList();
    }
}
