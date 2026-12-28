package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

class RoundRobinSidesTest {

	static IntStream teamCounts() {
		return IntStream.rangeClosed(2, 24);
	}

	@ParameterizedTest
	@MethodSource("teamCounts")
	void givenTeams_whenSchedulingEveryRound_thenEachPairMeetsOnceAndEachTeamPlaysOncePerRound(int teams) {
		// when
		var rounds = MatchdayGeneratorService.circleMethod(teams, fullRounds(teams));

		// then
		var pairs = new HashSet<List<Integer>>();
		for (var round : rounds) {
			var playing = new HashSet<Integer>();
			for (int[] pair : round) {
				assertThat(playing.add(pair[0])).as("team %d plays once in a round", pair[0]).isTrue();
				if (pair[1] == -1) continue;
				assertThat(playing.add(pair[1])).as("team %d plays once in a round", pair[1]).isTrue();
				assertThat(pairs.add(List.of(Math.min(pair[0], pair[1]), Math.max(pair[0], pair[1])))).as("a pair meets once").isTrue();
			}
			assertThat(playing).as("every team plays or has a bye").hasSize(teams);
		}
		assertThat(pairs).as("all pairs").hasSize(teams * (teams - 1) / 2);
	}

	@ParameterizedTest
	@MethodSource("teamCounts")
	void givenAnyNumberOfRounds_whenSchedulingOnce_thenSidesDifferByAtMostOneMatchAfterEveryRound(int teams) {
		for (int count = 1; count <= fullRounds(teams); count++) {
			// when
			var sides = sides(teams, MatchdayGeneratorService.circleMethod(teams, count));

			// then
			for (var side : sides) {
				for (int length = 1; length <= side.length(); length++) {
					assertThat(Math.abs(balance(side.substring(0, length)))).as("%d teams, %d rounds, sides %s", teams, count, side).isLessThanOrEqualTo(1);
				}
				assertThat(side).as("%d teams, %d rounds", teams, count).doesNotContain("HHH", "AAA");
			}
		}
	}

	@ParameterizedTest
	@MethodSource("teamCounts")
	void givenHomeAndAway_whenSchedulingTwice_thenEveryTeamIsAtHomeAsOftenAsAway(int teams) {
		for (int count = 1; count <= fullRounds(teams); count++) {
			// when
			var first = MatchdayGeneratorService.circleMethod(teams, count);
			var second = MatchdayGeneratorService.returnRounds(first);

			// then
			var all = new ArrayList<>(first);
			all.addAll(second);
			for (var side : sides(teams, all)) {
				assertThat(balance(side)).as("%d teams, %d rounds, sides %s", teams, count, side).isZero();
				assertThat(side).as("%d teams, %d rounds", teams, count).doesNotContain("HHH", "AAA");
			}
			if (count > 1) {
				assertThat(meetings(List.of(second.getFirst()))).as("%d teams, %d rounds: nobody meets the last opponent again at once", teams, count)
						.doesNotContainAnyElementsOf(meetings(List.of(first.getLast())).stream().map(List::reversed).toList());
			}
			assertThat(meetings(second)).as("the same matches with turned sides").containsExactlyInAnyOrderElementsOf(
					meetings(first).stream().map(List::reversed).toList());
		}
	}

	@Test
	void givenFourteenTeams_whenSchedulingTheReturn_thenNoPairMeetsAgainWithinTwelveMatchdays() {
		// when
		var first = MatchdayGeneratorService.circleMethod(14, 13);
		var second = MatchdayGeneratorService.returnRounds(first);

		// then
		for (int round = 0; round < 13; round++) {
			for (var meeting : meetings(List.of(second.get(round)))) {
				int earlier = IntStream.range(0, 13).filter(index -> meetings(List.of(first.get(index))).contains(meeting.reversed())).findFirst().orElseThrow();
				assertThat(13 + round - earlier).as("matchdays between both matches of %s", meeting).isGreaterThanOrEqualTo(12);
			}
		}
	}

	private static int fullRounds(int teams) {
		return teams % 2 == 0 ? teams - 1 : teams;
	}

	private static int balance(String sides) {
		return (int) sides.chars().map(side -> side == 'H' ? 1 : -1).sum();
	}

	private static List<List<Integer>> meetings(List<List<int[]>> rounds) {
		return rounds.stream().flatMap(List::stream).filter(pair -> pair[1] != -1).map(pair -> List.of(pair[0], pair[1])).toList();
	}

	private static List<String> sides(int teams, List<List<int[]>> rounds) {
		return IntStream.range(0, teams).mapToObj(team -> {
			var sides = new StringBuilder();
			for (var meeting : meetings(rounds)) {
				if (meeting.contains(team)) sides.append(meeting.getFirst() == team ? 'H' : 'A');
			}
			return sides.toString();
		}).toList();
	}
}
