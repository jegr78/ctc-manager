package org.ctc.domain.model;

import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RaceTest {

	private Team teamWithId(String shortName) {
		var team = new Team("Team " + shortName, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}

	@Test
	void givenNoOverride_whenGetHomeTeam_thenDelegatesToMatch() {
		// given
		var home = teamWithId("H");
		var away = teamWithId("A");
		var matchday = new Matchday(new SeasonPhase(new Season("S", 2026, 1), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "MD 1", 1);
		var match = new Match(matchday, home, away);

		var race = new Race();
		race.setMatch(match);

		// when / then
		assertThat(race.getHomeTeam()).isEqualTo(home);
		assertThat(race.getAwayTeam()).isEqualTo(away);
	}

	@Test
	void givenOverrideSet_whenGetHomeTeam_thenReturnsOverride() {
		// given
		var home = teamWithId("H");
		var away = teamWithId("A");
		var matchday = new Matchday(new SeasonPhase(new Season("S", 2026, 1), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "MD 1", 1);
		var match = new Match(matchday, home, away);

		var race = new Race();
		race.setMatch(match);
		race.setHomeTeamOverride(away);
		race.setAwayTeamOverride(home);

		// when / then
		assertThat(race.getHomeTeam()).isEqualTo(away);
		assertThat(race.getAwayTeam()).isEqualTo(home);
	}

	@Test
	void givenOnlyHomeOverride_whenGetAwayTeam_thenDelegatesToMatch() {
		// given
		var home = teamWithId("H");
		var away = teamWithId("A");
		var matchday = new Matchday(new SeasonPhase(new Season("S", 2026, 1), PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "MD 1", 1);
		var match = new Match(matchday, home, away);

		var race = new Race();
		race.setMatch(match);
		race.setHomeTeamOverride(away);

		// when / then
		assertThat(race.getHomeTeam()).isEqualTo(away);
		assertThat(race.getAwayTeam()).isEqualTo(away); // match delegation
	}

	@Test
	void givenNoMatchNoOverride_whenGetHomeTeam_thenReturnsNull() {
		// given
		var race = new Race();

		// when / then
		assertThat(race.getHomeTeam()).isNull();
		assertThat(race.getAwayTeam()).isNull();
	}

	@Test
	void givenReversedPlayoffRace_whenItIsSeated_thenHomeAwayAndScoreTurnAndAMissingTeamClearsBoth() {
		// given
		var first = teamWithId("H");
		var second = teamWithId("A");
		var matchup = new PlayoffMatchup();
		matchup.setTeam1(first);
		matchup.setTeam2(second);
		matchup.setHomeScore(30);
		matchup.setAwayScore(20);
		var race = new Race();
		race.setPlayoffMatchup(matchup);

		// when
		race.seatPlayoffTeams(true);

		// then
		assertThat(race.getHomeTeam()).isEqualTo(second);
		assertThat(race.getAwayTeam()).isEqualTo(first);
		assertThat(race.getHomeScore()).as("score of the home team").isEqualTo(20);
		assertThat(race.getAwayScore()).as("score of the away team").isEqualTo(30);

		// when
		matchup.setTeam1(null);
		race.seatPlayoffTeams(true);

		// then
		assertThat(race.hasTeamOverrides()).as("override without both teams").isFalse();
	}
}
