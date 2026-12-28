package org.ctc.domain.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffSeed;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;

/**
 * Who is at home in the races of a playoff matchup. The better seeded team is at home in race 1, unless an admin decided
 * otherwise, and further races alternate.
 */
public final class PlayoffHomeSides {

	private static final Pattern NUMBER = Pattern.compile("- (?:Race|Leg) (\\d{1,3})$");
	private static final Comparator<Race> ADDED = Comparator.comparingInt((Race race) -> race.getMatchday().getSortIndex())
			.thenComparing(Race::getDateTime, Comparator.nullsLast(Comparator.<Instant>naturalOrder())).thenComparing(Race::getId);

	private PlayoffHomeSides() {
	}

	public static Map<UUID, Integer> seedNumbers(List<PlayoffSeed> seeds) {
		return seeds.stream().collect(Collectors.toMap(seed -> seed.getTeam().getId(), PlayoffSeed::getSeed));
	}

	/** Whether team 2 is at home in race 1 by its lower seed number; team 1 is without two different numbers. */
	public static boolean team2IsBetterSeeded(Team team1, Team team2, Map<UUID, Integer> seeds) {
		var first = seeds.get(team1.getId());
		var second = seeds.get(team2.getId());
		return first != null && second != null && second < first;
	}

	/** The team at home in the race that pages call race 1, or in the first race to come. */
	public static Team homeOfRace1(PlayoffMatchup matchup, List<Race> races, Map<UUID, Integer> seeds) {
		if (!races.isEmpty()) return TieBreakRule.ordered(races).getFirst().getHomeTeam();
		return due(matchup, matchup.getTeam1(), matchup.getTeam2(), seeds) ? matchup.getTeam2() : matchup.getTeam1();
	}

	/** Whether team 2 is at home in race 1, from the races if there are any, else from the decision by hand or the seeds. */
	public static boolean startsWithTeam2(PlayoffMatchup matchup, List<Race> races, Map<UUID, Integer> seeds) {
		return races.isEmpty() ? due(matchup, matchup.getTeam1(), matchup.getTeam2(), seeds) : startsWithTeam2(races);
	}

	/** Gives a new race to the team with fewer home races among {@code others}, on equal numbers to the one at home in race 1. */
	public static void seatNew(Race race, List<Race> others, Map<UUID, Integer> seeds) {
		var matchup = race.getPlayoffMatchup();
		long ofTeam1 = others.stream().filter(other -> isAtHome(matchup.getTeam1(), other)).count();
		long ofTeam2 = others.size() - ofTeam1;
		race.seatPlayoffTeams(ofTeam1 == ofTeam2 ? startsWithTeam2(matchup, others, seeds) : ofTeam1 > ofTeam2);
	}

	/**
	 * The races in which these teams put team 2 at home, none while a team is missing. The side of race 1 is due by hand or
	 * by the seeds, but settled matchups and races with results or beside an imported race keep
	 * their sides. The imported one follows its match.
	 */
	static Set<UUID> reversed(PlayoffMatchup matchup, Team team1, Team team2, List<Race> races, Map<UUID, Integer> seeds) {
		if (team1 == null || team2 == null) return Set.of();
		boolean seated = matchup.isReady();
		var reversed = seated ? races.stream().filter(Race::hasTeamOverrides).map(Race::getId).collect(Collectors.toCollection(HashSet::new)) : planned(races);
		var own = races.stream().filter(race -> race.getMatch() == null).toList();
		reversed.retainAll(own.stream().map(Race::getId).toList());
		boolean fixed = matchup.isSettled() || matchup.isBye() || own.isEmpty() || own.size() < races.size() || own.stream().anyMatch(race -> !race.getResults().isEmpty());
		if (!fixed && due(matchup, team1, team2, seeds) != (seated && startsWithTeam2(own))) {
			own.stream().map(Race::getId).filter(id -> !reversed.remove(id)).toList().forEach(reversed::add);
		}
		return reversed;
	}

	private static boolean due(PlayoffMatchup matchup, Team team1, Team team2, Map<UUID, Integer> seeds) {
		return matchup.getManualTeam2Home() != null ? matchup.getManualTeam2Home() : team2IsBetterSeeded(team1, team2, seeds);
	}

	private static boolean startsWithTeam2(List<Race> races) {
		var even = planned(races);
		var first = races.stream().sorted(ADDED).filter(race -> !even.contains(race.getId())).findFirst().orElse(races.getFirst());
		return isAtHome(first.getPlayoffMatchup().getTeam2(), first) != even.contains(first.getId());
	}

	private static boolean isAtHome(Team team, Race race) {
		return team != null && race.getHomeTeam() != null && team.getId().equals(race.getHomeTeam().getId());
	}

	/** The races with team 2 at home if both alternate from the stored side of race 1 on. */
	public static Set<UUID> reversedInTurn(List<Race> races) {
		var even = planned(races);
		if (!startsWithTeam2(races)) return even;
		return races.stream().map(Race::getId).filter(id -> !even.contains(id)).collect(Collectors.toSet());
	}

	/** The even races by the number in their matchday's name; a race without one takes the first free number. */
	static Set<UUID> planned(List<Race> races) {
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
