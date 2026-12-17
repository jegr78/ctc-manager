package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.junit.jupiter.api.Test;

class SocialGraphicServiceTest {

	private final BroadcastGraphicService broadcast = mock(BroadcastGraphicService.class);
	private final StandingsGraphicService standings = mock(StandingsGraphicService.class);
	private final PowerRankingsGraphicService rankings = mock(PowerRankingsGraphicService.class);
	private final SocialGraphicService service = new SocialGraphicService(broadcast, mock(MatchdayPairingsGraphicService.class),
			mock(MatchdayResultsGraphicService.class), mock(MatchResultsGraphicService.class), standings, rankings,
			mock(org.ctc.domain.repository.SeasonPhaseRepository.class));

	private final Season season = new Season("Test Season", 2027, 1);
	private final SeasonPhase phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0);
	private final List<UUID> teams = List.of(UUID.randomUUID());

	@Test
	void whenParsingFormats_thenOnlyLandscapeAndPortraitAreKnownInAnyCase() {
		// when / then
		assertThat(SocialFormat.parse("portrait")).contains(SocialFormat.PORTRAIT);
		assertThat(SocialFormat.parse("LANDSCAPE")).contains(SocialFormat.LANDSCAPE);
		assertThat(SocialFormat.parse("square")).isEmpty();
		assertThat(SocialFormat.parse(null)).isEmpty();
		assertThat(SocialFormat.PORTRAIT.fileSuffix()).isEqualTo("-4x5");
	}

	@Test
	void givenStandings_whenPreviewedOrRenderedAsPortraits_thenRacecastKeepsNothing() throws Exception {
		// given
		when(standings.generateCombinedStandings(season, phase)).thenReturn(new byte[] {1});
		when(standings.generateStandingsPortraits(season, phase)).thenReturn(List.of(new byte[] {2}, new byte[] {3}));

		// when
		var preview = service.standings(season, phase, SocialFormat.LANDSCAPE, true);
		var portraits = service.standings(season, phase, SocialFormat.PORTRAIT, false);

		// then
		assertThat(preview).containsExactly(new byte[] {1});
		assertThat(portraits).hasSize(2);
		verifyNoInteractions(broadcast);
	}

	@Test
	void givenStandings_whenDownloadedAsLandscape_thenTheBroadcastCopyIsKept() throws Exception {
		// given
		when(broadcast.combinedStandings(season, phase)).thenReturn(new byte[] {4});

		// when
		var files = service.standings(season, phase, SocialFormat.LANDSCAPE, false);

		// then
		assertThat(files).containsExactly(new byte[] {4});
		verify(broadcast).combinedStandings(season, phase);
	}

	@Test
	void givenRankings_whenPreviewedOrRenderedAsPortraits_thenRacecastKeepsNothing() throws Exception {
		// given
		when(rankings.generateRankings(2027, 1, "Week 3", teams)).thenReturn(new byte[] {5});
		when(rankings.generateRankingsPortraits(2027, 1, "Week 3", teams)).thenReturn(List.of(new byte[] {6}));

		// when
		service.powerRankings(2027, 1, "Week 3", teams, SocialFormat.LANDSCAPE, true);
		service.powerRankings(2027, 1, "Week 3", teams, SocialFormat.PORTRAIT, false);

		// then
		verifyNoInteractions(broadcast);
	}

	@Test
	void givenRankings_whenDownloadedAsLandscape_thenTheBroadcastCopyIsKept() throws Exception {
		// given
		when(broadcast.powerRankings(2027, 1, "Week 3", teams)).thenReturn(new byte[] {7});

		// when
		service.powerRankings(2027, 1, "Week 3", teams, SocialFormat.LANDSCAPE, false);

		// then
		verify(broadcast).powerRankings(2027, 1, "Week 3", teams);
	}
}
