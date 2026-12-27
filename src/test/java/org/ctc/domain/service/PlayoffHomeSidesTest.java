package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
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
		PlayoffHomeSides.seatNew(first, List.of());
		PlayoffHomeSides.seatNew(second, List.of(first));
		PlayoffHomeSides.seatNew(third, List.of(first, second));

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
		PlayoffHomeSides.seatNew(added, List.of(imported));

		// then
		assertThat(added.getHomeTeam()).isEqualTo(alpha);
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, charlie, List.of(imported, added))).as("an imported race is never reversed").isEmpty();
	}

	@Test
	void givenBothTeamsKnown_whenOneIsReplaced_thenTheReversedRacesStayReversed() {
		// given
		var first = race("Final - Race 1", 1);
		first.seatPlayoffTeams(true);
		var second = race("Final - Race 2", 2);

		// when / then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, charlie, List.of(first, second))).containsExactly(first.getId());
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, null, List.of(first, second))).isEmpty();
	}

	@Test
	void givenAMissingTeam_whenItArrives_thenTheNumberInTheNameDecidesWhateverTheSortOrder() {
		// given
		var second = race("Final - Race 2", 1);
		var third = race("Final - Race 3", 2);
		var unnamed = race("Test own name", 0);
		matchup.setTeam2(null);

		// when / then
		assertThat(PlayoffHomeSides.reversed(matchup, alpha, bravo, List.of(third, second, unnamed))).containsExactly(second.getId());
	}

	@Test
	void givenRacesThatShareAName_whenPlanned_thenTheSortOrderNumbersThem() {
		// given
		var first = race("Test finals", 1);
		var second = race("Test finals", 2);

		// when / then
		assertThat(PlayoffHomeSides.planned(List.of(second, first))).containsExactly(second.getId());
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
