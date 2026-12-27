package org.ctc.domain.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Team;

/**
 * Who is at home in a new Swiss pairing: the team with the lower balance of home minus away matches, then the team that
 * was away on the latest matchday on which the two had different sides, then the better placed one.
 */
final class SwissHomeSides {

	private final Map<UUID, Integer> balances = new HashMap<>();
	private final Map<UUID, TreeMap<Integer, Boolean>> homeByMatchday = new HashMap<>();

	private SwissHomeSides() {
	}

	/** Counts the scheduled matches of a phase, walkovers included; a match counts once, by its own home team. */
	static SwissHomeSides of(Collection<Match> matches, Map<UUID, UUID> successors) {
		var sides = new SwissHomeSides();
		for (var match : matches) {
			if (!match.hasTwoTeams()) continue;
			int matchday = match.getMatchday().getSortIndex();
			sides.count(current(match.getHomeTeam(), successors), matchday, true);
			sides.count(current(match.getAwayTeam(), successors), matchday, false);
		}
		return sides;
	}

	boolean betterPlacedIsHome(Team better, Team other) {
		int difference = balances.getOrDefault(better.getId(), 0) - balances.getOrDefault(other.getId(), 0);
		if (difference != 0) return difference < 0;
		var ofOther = homeByMatchday.getOrDefault(other.getId(), new TreeMap<>());
		for (var matchday : homeByMatchday.getOrDefault(better.getId(), new TreeMap<>()).descendingMap().entrySet()) {
			var otherWasHome = ofOther.get(matchday.getKey());
			if (otherWasHome != null && !otherWasHome.equals(matchday.getValue())) return otherWasHome;
		}
		return true;
	}

	private void count(UUID team, int matchday, boolean home) {
		balances.merge(team, home ? 1 : -1, Integer::sum);
		homeByMatchday.computeIfAbsent(team, id -> new TreeMap<>()).put(matchday, home);
	}

	private static UUID current(Team team, Map<UUID, UUID> successors) {
		return successors.getOrDefault(team.getId(), team.getId());
	}
}
