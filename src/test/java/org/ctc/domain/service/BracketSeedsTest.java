package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Playoff;
import org.ctc.domain.model.PlayoffSeed;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.junit.jupiter.api.Test;

class BracketSeedsTest {

	private final PlayoffSeedRepository stored = mock(PlayoffSeedRepository.class);
	private final SeasonPhaseService phases = mock(SeasonPhaseService.class);
	private final BracketSeeds seeds = new BracketSeeds(stored, phases);
	private final Season season = new Season("Test", 2026, 1);
	private final List<Team> teams = Stream.of("OLD", "NEW", "AWY").map(BracketSeedsTest::team).toList();

	@Test
	void givenReplacedTeam_whenAskedForItsSeed_thenItAndItsSuccessorShareTheStoredOne() {
		// given
		teams.forEach(season::addTeam);
		season.getSeasonTeams().getFirst().setSuccessor(season.getSeasonTeams().get(1));
		var phase = known(PhaseTestFixtures.playoffPhase(season, "Test Playoffs", null, null));
		when(stored.findByPlayoffPhaseId(phase.getId())).thenReturn(List.of(new PlayoffSeed(new Playoff(phase, "Test"), teams.getFirst(), 10)));
		var matchday = new Matchday(phase, "Final", 1);

		// when / then
		assertThat(seeds.of(matchday)).as("the third team has no stored seed").isEqualTo(Map.of(teams.get(0).getId(), 10, teams.get(1).getId(), 10));
	}

	@Test
	void givenSeedsOfATeamAndItsSuccessors_whenAsked_thenTheOwnOneComesFirstInAnyOrder() {
		// given
		teams.forEach(season::addTeam);
		season.getSeasonTeams().get(0).setSuccessor(season.getSeasonTeams().get(1));
		season.getSeasonTeams().get(1).setSuccessor(season.getSeasonTeams().get(2));
		var bracket = new Playoff();
		var old = new PlayoffSeed(bracket, teams.get(0), 12);
		var middle = new PlayoffSeed(bracket, teams.get(1), 11);
		var active = new PlayoffSeed(bracket, teams.get(2), 13);

		// when / then
		assertThat(BracketSeeds.numbers(season, List.of(old, middle, active))).isEqualTo(BracketSeeds.numbers(season, List.of(active, middle, old)))
				.isEqualTo(Map.of(teams.get(0).getId(), 12, teams.get(1).getId(), 11, teams.get(2).getId(), 13));
		assertThat(BracketSeeds.numbers(season, List.of(old, active)).get(teams.get(1).getId())).as("the active team").isEqualTo(13);
		assertThat(BracketSeeds.numbers(season, List.of(old, middle)).get(teams.get(2).getId())).as("the lowest one").isEqualTo(11);
	}

	@Test
	void givenRegularMatchday_whenAskedForASeed_thenThereIsNone() {
		// given
		var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);

		// when / then
		assertThat(seeds.of(matchday)).isEmpty();
	}

	private SeasonPhase known(SeasonPhase phase) {
		phase.setId(UUID.randomUUID());
		when(phases.findById(phase.getId())).thenReturn(phase);
		return phase;
	}

	private static Team team(String name) {
		var team = new Team(name, name);
		team.setId(UUID.randomUUID());
		return team;
	}
}
