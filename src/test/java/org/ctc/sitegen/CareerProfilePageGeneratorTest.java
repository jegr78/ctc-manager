package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverStatsService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.TeamStats;
import org.ctc.sitegen.model.TeamLooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CareerProfilePageGeneratorTest {

	@TempDir Path out;

	@Test
	void givenSeveralTeams_whenGeneratingCareers_thenThePlacesOfTheSeasonsAreReadOnce() throws Exception {
		// given
		var stats = mock(TeamStatsService.class);
		var standings = mock(StandingsService.class);
		var teams = mock(TeamRepository.class);
		var season = new Season("Test careers", 2098, 1);
		season.setId(UUID.randomUUID());
		var alpha = team("Alpha");
		var bravo = team("Bravo");
		Map<UUID, Map<UUID, Integer>> places = Map.of(season.getId(), Map.of(alpha.getId(), 1));
		when(stats.finalPlaces(any())).thenReturn(places);
		when(stats.find(any(), any(), same(places))).thenReturn(Optional.of(mock(TeamStats.class)));
		when(standings.calculateAlltimeStandings(List.of(season)))
				.thenReturn(List.of(new StandingsService.TeamStanding(alpha), new StandingsService.TeamStanding(bravo)));
		when(teams.findById(alpha.getId())).thenReturn(Optional.of(alpha));
		when(teams.findById(bravo.getId())).thenReturn(Optional.of(bravo));
		var generator = new CareerProfilePageGenerator(mock(TemplateWriter.class), mock(DriverStatsService.class), stats, standings,
				mock(PsnAliasRepository.class), teams, mock(org.ctc.domain.repository.SeasonTeamRepository.class));

		// when
		var written = generator.generateTeams(out, List.of(season), TeamLooks.withoutLogos(), java.util.Set.of(), Map.of(), "", "", new SiteGeneratorService.GenerationResult()).keySet();

		// then
		assertThat(written).containsExactly(alpha.getId(), bravo.getId());
		verify(stats, times(1)).finalPlaces(any());
	}

	private static Team team(String name) {
		var team = new Team("Test " + name, "T-" + name);
		team.setId(UUID.randomUUID());
		return team;
	}
}
