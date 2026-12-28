package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class SwissHomeSidesTest {

	/** The pairings of a played season, one line per round. */
	private static final List<String> PAIRINGS = List.of(
			"T09-T03 T04-T12 T01-T10 T11-T06 T08-T05 T14-T07 T02-T13",
			"T11-T09 T04-T14 T01-T02 T03-T05 T06-T08 T12-T13 T10-T07",
			"T04-T11 T05-T01 T07-T03 T12-T08 T06-T09 T10-T02 T13-T14",
			"T01-T11 T08-T07 T06-T12 T02-T04 T05-T10 T09-T14 T13-T03",
			"T01-T04 T14-T11 T09-T05 T12-T02 T03-T08 T10-T13 T07-T06",
			"T04-T09 T07-T01 T11-T03 T05-T12 T02-T14 T06-T10 T08-T13",
			"T05-T04 T03-T14 T13-T06 T09-T01 T12-T07 T02-T11 T10-T08",
			"T12-T09 T06-T04 T14-T01 T11-T05 T03-T10 T08-T02 T07-T13");
	/** The table after rounds 1 to 7. */
	private static final List<String> TABLES = List.of(
			"T11 T05 T14 T09 T04 T02 T01 T10 T13 T12 T03 T07 T08 T06",
			"T11 T04 T05 T01 T02 T10 T14 T09 T13 T06 T03 T12 T08 T07",
			"T11 T01 T04 T14 T09 T02 T05 T13 T10 T03 T06 T12 T08 T07",
			"T01 T11 T04 T09 T05 T03 T02 T14 T12 T06 T10 T13 T08 T07",
			"T04 T09 T01 T05 T14 T11 T03 T12 T02 T06 T10 T13 T08 T07",
			"T04 T01 T11 T09 T05 T02 T12 T14 T03 T10 T06 T08 T13 T07",
			"T04 T01 T09 T11 T05 T03 T10 T12 T02 T14 T06 T08 T13 T07");

	private final Map<String, Team> teams = new HashMap<>();
	private final Map<Integer, Matchday> days = new HashMap<>();
	private final List<Match> matches = new ArrayList<>();
	private final Map<UUID, UUID> successors = new HashMap<>();

	@Test
	void givenThePairingsOfASeason_whenReplayed_thenHomeAndAwayMatchesAreEven() {
		// when
		for (int round = 1; round <= PAIRINGS.size(); round++) {
			var table = round == 1 ? List.<String>of() : Arrays.asList(TABLES.get(round - 2).split(" "));
			var sides = sides();
			for (var pairing : PAIRINGS.get(round - 1).split(" ")) {
				var names = pairing.split("-");
				boolean listedFirst = table.indexOf(names[0]) <= table.indexOf(names[1]);
				var better = team(names[listedFirst ? 0 : 1]);
				var other = team(names[listedFirst ? 1 : 0]);
				boolean betterAtHome = sides.betterPlacedIsHome(better, other);
				matches.add(withRace(new Match(day(round), betterAtHome ? better : other, betterAtHome ? other : better)));
			}
		}

		// then
		var homeMatches = teams.values().stream()
				.map(team -> matches.stream().filter(match -> match.getHomeTeam() == team).count()).sorted().toList();
		assertThat(homeMatches).containsExactly(3L, 4L, 4L, 4L, 4L, 4L, 4L, 4L, 4L, 4L, 4L, 4L, 4L, 5L);
	}

	@Test
	void givenDifferentBalances_whenPaired_thenTheTeamWithFewerHomeMatchesIsAtHome() {
		// given
		played(1, "T01", "T03");
		played(1, "T04", "T02");

		// when / then
		assertThat(home("T01", "T02")).isEqualTo("T02");
	}

	@Test
	void givenEqualBalances_whenPaired_thenTheTeamThatWasAwayOnTheLatestDifferingMatchdayIsAtHome() {
		// given
		played(1, "T03", "T01");
		played(1, "T02", "T04");
		played(2, "T01", "T05");
		played(2, "T06", "T02");
		played(3, "T01", "T07");
		played(3, "T02", "T08");
		played(4, "T09", "T01");
		played(4, "T10", "T02");

		// when / then
		assertThat(home("T01", "T02")).as("matchdays 3 and 4 had the same sides, on matchday 2 T02 was away").isEqualTo("T02");
		assertThat(home("T02", "T01")).as("the table does not matter").isEqualTo("T02");
	}

	@Test
	void givenNoDifference_whenPaired_thenTheBetterPlacedTeamIsAtHome() {
		// given
		played(1, "T01", "T03");
		played(1, "T02", "T04");

		// when / then
		assertThat(home("T01", "T02")).isEqualTo("T01");
		assertThat(home("T02", "T01")).isEqualTo("T02");
	}

	@Test
	void givenAByeAndAMatchWithoutAnOpponent_whenPaired_thenNeitherCountsAsAHomeMatch() {
		// given
		var bye = new Match(day(1), team("T01"), null);
		bye.setBye(true);
		matches.add(withRace(bye));
		matches.add(withRace(new Match(day(2), team("T01"), null)));

		// when / then
		assertThat(home("T01", "T02")).isEqualTo("T01");
	}

	@Test
	void givenAWalkoverOfAReplacedTeam_whenItsSuccessorIsPaired_thenTheHomeMatchCountsForTheSuccessor() {
		// given
		played(1, "T09", "T03");
		matches.getLast().setWalkoverTeam(team("T03"));
		successors.put(team("T09").getId(), team("T01").getId());

		// when / then
		assertThat(home("T01", "T02")).isEqualTo("T02");
	}

	@Test
	void givenTheOnlyRaceHasOtherSidesThanItsMatch_whenPaired_thenTheRaceCounts() {
		// given
		played(1, "T01", "T03");
		var race = matches.getLast().getRaces().getFirst();
		race.setHomeTeamOverride(team("T03"));
		race.setAwayTeamOverride(team("T01"));

		// when / then
		assertThat(home("T02", "T01")).as("T01 was away").isEqualTo("T01");
	}

	@Test
	void givenAMatchWithTwoRaces_whenPaired_thenItCountsOnceByRaceOne() {
		// given
		played(1, "T01", "T03");
		var second = new Race();
		second.setMatch(matches.getLast());
		second.setMatchday(matches.getLast().getMatchday());
		second.setHomeTeamOverride(team("T03"));
		second.setAwayTeamOverride(team("T01"));
		matches.getLast().getRaces().addFirst(second);

		// when / then
		assertThat(home("T01", "T02")).isEqualTo("T02");
	}

	private static Match withRace(Match match) {
		var race = new Race();
		race.setMatch(match);
		race.setMatchday(match.getMatchday());
		match.getRaces().add(race);
		return match;
	}

	private String home(String better, String other) {
		return sides().betterPlacedIsHome(team(better), team(other)) ? better : other;
	}

	private SwissHomeSides sides() {
		return SwissHomeSides.of(matches.stream().flatMap(match -> match.getRaces().stream()).toList(), successors);
	}

	private void played(int round, String home, String away) {
		matches.add(withRace(new Match(day(round), team(home), team(away))));
	}

	private Matchday day(int round) {
		return days.computeIfAbsent(round, number -> new Matchday(null, "Round " + number, number));
	}

	private Team team(String name) {
		return teams.computeIfAbsent(name, key -> {
			var team = new Team("Test " + key, key);
			team.setId(UUID.randomUUID());
			return team;
		});
	}
}
