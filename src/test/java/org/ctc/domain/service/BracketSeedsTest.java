package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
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
		assertThat(seeds.seedOf(matchday, teams.get(0))).contains(10);
		assertThat(seeds.seedOf(matchday, teams.get(1))).contains(10);
		assertThat(seeds.seedOf(matchday, teams.get(2))).as("no stored seed").isEmpty();
	}

	@Test
	void givenRegularMatchday_whenAskedForASeed_thenThereIsNone() {
		// given
		var matchday = PhaseTestFixtures.matchdayInRegularPhase(season, "MD 1", 1);

		// when / then
		assertThat(seeds.seedOf(matchday, teams.getFirst())).isEmpty();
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
