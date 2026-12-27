package org.ctc.domain.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;

/** Who is at home in the races of a playoff matchup: both teams in turn, and a race keeps the side it was added with. */
public final class PlayoffHomeSides {

	private static final Pattern NUMBER = Pattern.compile("- (?:Race|Leg) (\\d{1,3})$");
	private static final Comparator<Race> ADDED = Comparator.comparingInt((Race race) -> race.getMatchday().getSortIndex())
			.thenComparing(Race::getDateTime, Comparator.nullsLast(Comparator.<Instant>naturalOrder())).thenComparing(Race::getId);

	private PlayoffHomeSides() {
	}

	/** Gives a new race to the team with fewer home races among {@code others}, at first to team 1. */
	public static void seatNew(Race race, List<Race> others) {
		var team1 = race.getPlayoffMatchup().getTeam1().getId();
		long ofTeam1 = others.stream().filter(other -> other.getHomeTeam() != null && other.getHomeTeam().getId().equals(team1)).count();
		race.seatPlayoffTeams(ofTeam1 > others.size() - ofTeam1);
	}

	/** The races in which these teams put team 2 at home, none while a team is missing; an imported race follows its match. */
	static Set<UUID> reversed(PlayoffMatchup matchup, Team team1, Team team2, List<Race> races) {
		if (team1 == null || team2 == null) return Set.of();
		var planned = matchup.isReady() ? races.stream().filter(Race::hasTeamOverrides).map(Race::getId).collect(Collectors.toCollection(HashSet::new)) : planned(races);
		races.stream().filter(race -> race.getMatch() != null).map(Race::getId).forEach(planned::remove);
		return planned;
	}

	/** The even races by the number in their matchday's name; a race without one takes the first free number. */
	public static Set<UUID> planned(List<Race> races) {
		var taken = new HashSet<Integer>();
		var reversed = new HashSet<UUID>();
		var unnamed = new ArrayList<Race>();
		for (var race : races.stream().sorted(ADDED).toList()) {
			var number = NUMBER.matcher(race.getMatchday().getLabel());
			if (!number.find() || !taken.add(Integer.parseInt(number.group(1)))) unnamed.add(race);
			else if (Integer.parseInt(number.group(1)) % 2 == 0) reversed.add(race.getId());
		}
		int next = 1;
		for (var race : unnamed) {
			while (!taken.add(next)) next++;
			if (next % 2 == 0) reversed.add(race.getId());
		}
		return reversed;
	}
}
