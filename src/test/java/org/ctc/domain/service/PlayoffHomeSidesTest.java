package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class PlayoffHomeSidesTest {

	private final Team alpha = team("ALF");
	private final Team bravo = team("BRV");
	private final Team charlie = team("CHA");
	private final PlayoffMatchup matchup = new PlayoffMatchup();

	PlayoffHomeSidesTest() {
		matchup.setTeam1(alpha);
		matchup.setTeam2(bravo);
	}

	@Test
	void givenRacesAddedInTurn_whenSeated_thenTheTeamWithFewerHomeRacesGetsTheNext() {
		// given
		var first = race("Final - Race 1", 1);
		var second = race("Final - Race 2", 2);
		var third = race("Final - Race 3", 3);

		// when
		PlayoffHomeSides.seatNew(first, List.of(), Map.of());
		PlayoffHomeSides.seatNew(second, List.of(first), Map.of());
		PlayoffHomeSides.seatNew(third, List.of(first, second), Map.of());

		// then
		assertThat(List.of(first, second, third)).extracting(Race::getHomeTeam).containsExactly(alpha, bravo, alpha);
	}

	@Test
	void givenAnImportedHomeRaceOfTheSecondTeam_whenARaceIsAdded_thenItBelongsToTheFirstTeam() {
		// given
		var imported = race("Final", 1);
		var match = new Match();
		match.setHomeTeam(bravo);
		match.setAwayTeam(alpha);
		imported.setMatch(match);
		var added = race("Final - Race 2", 2);

		// when
		PlayoffHomeSides.seatNew(added, List.of(imported), Map.of());

		// then
		assertThat(added.getHomeTeam()).isEqualTo(alpha);
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, charlie, List.of(imported, added), Map.of())).as("an imported race is never reversed").isEmpty();
	}

	@Test
	void givenNamesThatCountTheMatch_whenPlanned_thenOnlyTheNumberOfTheRaceDecides() {
		// given
		var second = race("Places 5-8 - Match 1 - Race 2", 1);
		var first = race("Places 5-8 - Match 1 - Race 1", 2);

		// when / then
		assertThat(PlayoffHomeSides.planned(List.of(second, first))).containsExactly(second.getId());
		assertThat(PlayoffHomeSides.planned(List.of(race("Places 9-12 - Match 2", 1)))).as("the number of the match is none of a race").isEmpty();
	}

	@Test
	void givenSidesSetByHand_whenATeamIsReplaced_thenTheySurviveUntilATeamIsMissing() {
		// given
		var first = race("Final - Race 1", 1);
		first.seatPlayoffTeams(true);
		var second = race("Final - Race 2", 2);
		matchup.setManualTeam2Home(true);

		// when / then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, charlie, List.of(first, second), Map.of())).containsExactly(first.getId());
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, null, List.of(first, second), Map.of())).isEmpty();
	}

	@Test
	void givenAMissingTeam_whenItArrives_thenTheNumberInTheNameDecidesWhateverTheSortOrder() {
		// given
		var second = race("Final - Race 2", 1);
		var third = race("Final - Race 3", 2);
		var unnamed = race("Test own name", 0);
		matchup.setTeam2(null);

		// when / then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, bravo, List.of(third, second, unnamed), Map.of())).containsExactly(second.getId());
	}

	@Test
	void givenRacesThatShareAName_whenPlanned_thenTheSortOrderNumbersThem() {
		// given
		var first = race("Test finals", 1);
		var second = race("Test finals", 2);

		// when / then
		assertThat(PlayoffHomeSides.reversedInTurn(List.of(second, first))).containsExactly(second.getId());
	}

	@Test
	void givenTheSecondTeamIsBetterSeeded_whenRacesAreAdded_thenItIsAtHomeFirstAndTheSidesAlternate() {
		// given
		var first = race("Final - Race 1", 1);
		var second = race("Final - Race 2", 2);
		var third = race("Final - Race 3", 3);
		var seeds = seeds(5, 2);

		// when
		PlayoffHomeSides.seatNew(first, List.of(), seeds);
		PlayoffHomeSides.seatNew(second, List.of(first), seeds);
		PlayoffHomeSides.seatNew(third, List.of(first, second), seeds);

		// then
		assertThat(List.of(first, second, third)).extracting(Race::getHomeTeam).containsExactly(bravo, alpha, bravo);
	}

	@Test
	void givenOlderRacesThatStartWithTheWorseSeed_whenAThirdIsAdded_thenItContinuesTheirOrder() {
		// given
		var first = race("Final - Race 1", 1);
		var second = race("Final - Race 2", 2);
		second.seatPlayoffTeams(true);
		var third = race("Final - Race 3", 3);

		// when
		PlayoffHomeSides.seatNew(third, List.of(first, second), seeds(2, 1));

		// then
		assertThat(third.getHomeTeam()).isEqualTo(alpha);
	}

	@Test
	void givenAMissingOrAnEqualSeed_whenTheFirstRaceIsAdded_thenTeamOneIsAtHome() {
		// given
		var race = race("Final", 1);

		// when / then
		for (var seeds : List.of(Map.of(bravo.getId(), 1), Map.of(alpha.getId(), 1), seeds(1, 1))) {
			PlayoffHomeSides.seatNew(race, List.of(), seeds);
			assertThat(race.getHomeTeam()).as("seeds %s", seeds.values()).isEqualTo(alpha);
		}
	}

	@Test
	void givenOnlyRaceTwoIsLeft_whenABetterSeedArrives_thenItHasTheOtherTeamAtHome() {
		// given
		var second = race("Final - Race 2", 2);
		second.seatPlayoffTeams(true);
		var seeds = Map.of(alpha.getId(), 2, bravo.getId(), 3, charlie.getId(), 1);

		// when / then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, charlie, List.of(second), seeds)).as("charlie is at home in race 1").isEmpty();
	}

	@Test
	void givenRacesWithResults_whenTheSeedsSayOtherwise_thenTheSidesStay() {
		// given
		var first = race("Final - Race 1", 1);
		first.getResults().add(new RaceResult());
		var second = race("Final - Race 2", 2);
		second.seatPlayoffTeams(true);

		// when / then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, bravo, List.of(first, second), seeds(2, 1))).containsExactly(second.getId());
	}

	@Test
	void givenASettledMatchup_whenTheSeedsSayOtherwise_thenTheSidesStay() {
		// given
		var first = race("Final - Race 1", 1);
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, bravo, List.of(first), seeds(2, 1))).as("an open matchup turns").containsExactly(first.getId());

		// when
		matchup.setNotPlayed(true);

		// then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, bravo, List.of(first), seeds(2, 1))).as("not played").isEmpty();

		// when
		matchup.setNotPlayed(false);
		matchup.setWinner(alpha);

		// then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, bravo, List.of(first), seeds(2, 1))).as("winner by hand or walkover").isEmpty();
	}

	@Test
	void givenAnImportedRaceWithASubTeamOfTheSecondTeamAtHome_whenReadOrExtended_thenItCountsForTheSecondTeam() {
		// given
		var sub = team("BR2");
		sub.setParentTeam(bravo);
		var match = new Match();
		match.setHomeTeam(sub);
		match.setAwayTeam(alpha);
		var imported = race("Final - Race 1", 1);
		imported.setMatch(match);
		var added = race("Final - Race 2", 2);

		// when
		PlayoffHomeSides.seatNew(added, List.of(imported), Map.of());

		// then
		assertThat(PlayoffHomeSides.startsWithTeam2(matchup, List.of(imported), Map.of())).isTrue();
		assertThat(added.getHomeTeam()).isEqualTo(alpha);
	}

	private Map<UUID, Integer> seeds(int ofAlpha, int ofBravo) {
		return Map.of(alpha.getId(), ofAlpha, bravo.getId(), ofBravo);
	}

	private Race race(String matchdayLabel, int sortIndex) {
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(new Matchday(null, matchdayLabel, sortIndex));
		race.setPlayoffMatchup(matchup);
		return race;
	}

	private static Team team(String shortName) {
		var team = new Team("Test " + shortName, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}
}
