package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class PlayoffPlacesTest {

	private final Season season = new Season("Test places", 2098, 1);
	private final Playoff playoff = new Playoff(new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.BRACKET, 1), "Test playoff");
	private final Team[] teams = java.util.stream.IntStream.range(0, 8).mapToObj(PlayoffPlacesTest::team).toArray(Team[]::new);

	@Test
	void givenNotPlayedMatchWithAnEmptySlot_whenReadingPlaces_thenTheEmptySlotIsSkipped() {
		// given
		match(round(0, 3), teams[0], null, null).setNotPlayed(true);

		// when / then
		assertThat(PlayoffPlaces.decided(playoff)).containsExactly(new PlayoffPlaces.Place(3, teams[0]));
	}

	@Test
	void givenWinnerWhoIsNoParticipantAndAnEmptySlot_whenReadingPlaces_thenTheEmptySlotIsSkipped() {
		// given
		match(round(0, 1), teams[0], null, teams[7]);

		// when / then
		assertThat(PlayoffPlaces.decided(playoff)).containsExactly(new PlayoffPlaces.Place(2, teams[0]));
		assertThat(PlayoffPlaces.counted(season, List.of(playoff), Map.of())).containsEntry(teams[0].getId(), 2).hasSize(1);
	}

	@Test
	void givenDecidedTitle_whenCounting_thenBeatenTeamsGetTheBestPlaceOfTheirRound() {
		// given
		quarterAndSemifinals();
		match(round(2, 1), teams[0], teams[2], teams[0]);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff), Map.of());

		// then
		assertThat(java.util.Arrays.stream(teams).map(team -> counted.get(team.getId())).toList())
				.as("champion, quarterfinal, finalist, quarterfinal, semifinal, quarterfinal, semifinal, quarterfinal")
				.containsExactly(1, 5, 2, 5, 3, 5, 3, 5);
	}

	@Test
	void givenOpenTitle_whenCounting_thenOnlyDecidedPlacesCount() {
		// given
		quarterAndSemifinals();
		match(round(2, 1), teams[0], teams[2], null);
		match(round(3, 3), teams[4], teams[6], teams[6]);

		// when / then
		assertThat(PlayoffPlaces.counted(season, List.of(playoff), Map.of()))
				.containsOnly(Map.entry(teams[6].getId(), 3), Map.entry(teams[4].getId(), 4));
	}

	@Test
	void givenPlacementMatches_whenCounting_thenTheirPlaceWinsOverTheRound() {
		// given
		quarterAndSemifinals();
		match(round(2, 1), teams[0], teams[2], teams[0]);
		match(round(3, 3), teams[4], teams[6], teams[6]);
		var consolation = round(4, 5);
		match(consolation, teams[1], teams[3], teams[1]);
		match(consolation, teams[5], teams[7], teams[5]);
		match(round(5, 5), teams[1], teams[5], null).setNotPlayed(true);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff), Map.of());

		// then
		assertThat(counted).as("decided by the third place match").containsEntry(teams[6].getId(), 3).containsEntry(teams[4].getId(), 4);
		assertThat(counted).as("share the place that was not played for").containsEntry(teams[1].getId(), 5).containsEntry(teams[5].getId(), 5);
		assertThat(counted).as("lost the quarterfinal and the placement semifinal").containsEntry(teams[3].getId(), 7).containsEntry(teams[7].getId(), 7);
	}

	@Test
	void givenTeamOnlyInAPlacementBracket_whenCounting_thenItsLostRoundDoesNotCount() {
		// given
		match(round(0, 1), teams[0], teams[1], teams[0]);
		var placement = new Playoff(new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.BRACKET, 2), "Test placement");
		var semifinals = round(placement, 0, 3);
		match(semifinals, teams[2], teams[3], teams[2]);
		match(semifinals, teams[4], teams[5], teams[4]);

		// when / then
		assertThat(PlayoffPlaces.counted(season, List.of(playoff, placement), Map.of())).containsOnlyKeys(teams[0].getId(), teams[1].getId());
	}

	@Test
	void givenTwoTeamsOfOneOrganisation_whenOneWinsTheTitleAndTheOtherPlaysOn_thenTheOrganisationIsChampion() {
		// given
		quarterAndSemifinals();
		match(round(2, 1), teams[0], teams[2], teams[0]);
		match(round(3, 3), teams[4], teams[6], teams[4]);
		java.util.function.Predicate<Team> organisation = team -> teams[0].equals(team) || teams[4].equals(team);

		// when / then
		assertThat(TeamStatsService.playoffResult(playoff.getRounds(), organisation)).isEqualTo("Champion");
		assertThat(TeamStatsService.playoffResult(playoff.getRounds(), teams[4]::equals)).as("its other team alone").isEqualTo("3rd place");
	}

	@Test
	void givenOnlyAFinalOfTwoGroups_whenCounting_thenTheOtherTeamsFollowAndShareThePlaceOfTheirGroupRank() {
		// given
		match(round(0, 1), teams[0], teams[4], teams[0]);
		var ranks = ranks(1, 2, 3, 4, 1, 2, 3, 4);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff), ranks);

		// then
		assertThat(places(counted)).as("two groups of four behind the finalists").containsExactly(1, 3, 5, 7, 2, 3, 5, 7);
	}

	@Test
	void givenGroupsOfDifferentSize_whenCounting_thenABetterGroupRankStandsAbove() {
		// given
		match(round(0, 1), teams[0], teams[1], teams[0]);
		var ranks = ranks(1, 2, 3, 4, 1, 2, 3);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff), ranks);

		// then
		assertThat(places(counted)).as("first and second of the small group, both thirds, then the fourth").containsExactly(1, 2, 5, 7, 3, 4, 5, null);
	}

	@Test
	void givenOneTable_whenCounting_thenTheOtherTeamsFollowInItsOrder() {
		// given
		match(round(0, 1), teams[3], teams[1], teams[3]);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff), ranks(1, 2, 3, 4));

		// then
		assertThat(places(counted)).as("the leader of the table did not play the final").startsWith(3, 2, 4, 1);
	}

	@Test
	void givenOpenTitle_whenCounting_thenTeamsOutsideTheBracketGetNoPlace() {
		// given
		match(round(0, 1), teams[0], teams[1], null);

		// when / then
		assertThat(PlayoffPlaces.counted(season, List.of(playoff), ranks(1, 2, 3))).isEmpty();
	}

	@Test
	void givenOpenPlacementMatches_whenCounting_thenTheirTeamsStandBetweenTheTitleBracketAndTheRest() {
		// given
		match(round(0, 1), teams[0], teams[4], teams[0]);
		var placement = new Playoff(new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.BRACKET, 2), "Test placement");
		var semifinals = round(placement, 0, 3);
		match(semifinals, teams[1], teams[6], teams[1]);
		match(semifinals, teams[5], teams[2], null);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff, placement), ranks(1, 2, 3, 4, 1, 2, 3, 4));

		// then
		assertThat(places(counted)).as("both runners-up 3rd, both thirds 5th, the teams without a match 7th")
				.containsExactly(1, 3, 5, 7, 2, 3, 5, 7);
	}

	@Test
	void givenDecidedAndOpenPlacementMatches_whenCounting_thenADecidedPlaceIsNotGivenAgain() {
		// given
		match(round(0, 1), teams[0], teams[1], teams[0]);
		var placement = new Playoff(new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.BRACKET, 2), "Test placement");
		match(round(placement, 0, 3), teams[3], teams[2], teams[3]);
		match(round(placement, 1, 5), teams[4], teams[5], null);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff, placement), ranks(1, 2, 5, 6, 3, 4, 7));

		// then
		assertThat(places(counted)).containsExactly(1, 2, 4, 3, 5, 6, 7, null);
	}

	@Test
	void givenOnlyTheLastPlacementMatchDecided_whenCounting_thenOpenTeamsTakeTheFreePlacesAboveIt() {
		// given
		match(round(0, 1), teams[0], teams[1], teams[0]);
		var placement = new Playoff(new SeasonPhase(season, PhaseType.PLACEMENT, PhaseLayout.BRACKET, 2), "Test placement");
		match(round(placement, 0, 3), teams[2], teams[3], null);
		match(round(placement, 1, 5), teams[4], teams[5], null).setNotPlayed(true);

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff, placement), ranks(1, 2, 5, 6, 3, 4, 7));

		// then
		assertThat(places(counted)).as("the last two bracket teams share 5th").containsExactly(1, 2, 3, 4, 5, 5, 7, null);
	}

	@Test
	void givenFinalistReplacedLater_whenCounting_thenItsSuccessorIsNoTeamOutsideTheBracket() {
		// given
		match(round(0, 1), teams[0], teams[1], teams[0]);
		var replaced = new SeasonTeam(season, teams[1]);
		var successor = new SeasonTeam(season, teams[2]);
		replaced.setSuccessor(successor);
		season.getSeasonTeams().addAll(List.of(replaced, successor));

		// when
		var counted = PlayoffPlaces.counted(season, List.of(playoff), Map.of(teams[2].getId(), 1, teams[3].getId(), 2, teams[0].getId(), 3));

		// then
		assertThat(places(counted)).startsWith(1, null, 2, 3);
	}

	/** The regular ranks of the teams in their order. */
	private Map<UUID, Integer> ranks(int... ranks) {
		return java.util.stream.IntStream.range(0, ranks.length).boxed()
				.collect(java.util.stream.Collectors.toMap(index -> teams[index].getId(), index -> ranks[index]));
	}

	private List<Integer> places(Map<UUID, Integer> counted) {
		return java.util.Arrays.stream(teams).map(team -> counted.get(team.getId())).toList();
	}

	private void quarterAndSemifinals() {
		var quarters = round(0, 1);
		for (int i = 0; i < 8; i += 2) match(quarters, teams[i], teams[i + 1], teams[i]);
		var semis = round(1, 1);
		match(semis, teams[0], teams[4], teams[0]);
		match(semis, teams[2], teams[6], teams[2]);
	}

	private PlayoffRound round(int index, int bestPlace) {
		return round(playoff, index, bestPlace);
	}

	private static PlayoffRound round(Playoff bracket, int index, int bestPlace) {
		var round = new PlayoffRound(bracket, "Test round " + index, index);
		round.setBestPlace(bestPlace);
		bracket.getRounds().add(round);
		return round;
	}

	private static PlayoffMatchup match(PlayoffRound round, Team first, Team second, Team winner) {
		var match = new PlayoffMatchup(round, round.getMatchups().size()) {
			@Override
			public List<Race> getRaces() {
				throw new AssertionError("places need no races");
			}
		};
		match.setTeam1(first);
		match.setTeam2(second);
		match.setWinner(winner);
		round.getMatchups().add(match);
		return match;
	}

	private static Team team(int number) {
		var team = new Team("Test Team " + number, "T-" + number);
		team.setId(UUID.randomUUID());
		return team;
	}
}
