package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.PowerRankingService.Sheet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BroadcastGraphicServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};

    @TempDir
    Path uploads;

    private final MatchdayPairingsGraphicService pairings = mock(MatchdayPairingsGraphicService.class);
    private final MatchdayScheduleGraphicService matchdaySchedule = mock(MatchdayScheduleGraphicService.class);
    private final PlayoffRoundOverviewGraphicService roundOverview = mock(PlayoffRoundOverviewGraphicService.class);
    private final PlayoffRoundScheduleGraphicService roundSchedule = mock(PlayoffRoundScheduleGraphicService.class);
    private final PowerRankingsGraphicService powerRankings = mock(PowerRankingsGraphicService.class);
    private final StandingsGraphicService standings = mock(StandingsGraphicService.class);
    private final PowerRankingService savedRankings = mock(PowerRankingService.class);
    private BroadcastGraphicStore store;
    private BroadcastGraphicService service;

    @BeforeEach
    void setUp() {
        store = new BroadcastGraphicStore(uploads.toString());
        service = new BroadcastGraphicService(pairings, matchdaySchedule, roundOverview, roundSchedule, powerRankings, standings, store, savedRankings);
    }

    @Test
    void givenAMatchday_whenRenderingItsPairings_thenTheBytesAreReturnedAndStoredAsMatchups() throws Exception {
        // given
        var matchday = matchday();
        when(pairings.generatePairings(matchday)).thenReturn(PNG);

        // when
        var png = service.matchdayPairings(matchday);

        // then
        assertThat(png).isEqualTo(PNG);
        assertThat(store.matchday(matchday.getId(), Kind.MATCHUPS)).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
    }

    @Test
    void givenAMatchday_whenRenderingItsSchedule_thenTheBytesAreReturnedAndStoredAsSchedule() throws Exception {
        // given
        var matchday = matchday();
        when(matchdaySchedule.generateSchedule(matchday)).thenReturn(PNG);

        // when
        var png = service.matchdaySchedule(matchday);

        // then
        assertThat(png).isEqualTo(PNG);
        assertThat(store.matchday(matchday.getId(), Kind.SCHEDULE)).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
    }

    @Test
    void givenAPlayoffRound_whenRenderingItsOverview_thenTheBytesAreReturnedAndStoredAsMatchups() throws Exception {
        // given
        var round = round();
        when(roundOverview.generateOverview(round)).thenReturn(PNG);

        // when
        var png = service.roundOverview(round);

        // then
        assertThat(png).isEqualTo(PNG);
        assertThat(store.round(round.getId(), Kind.MATCHUPS)).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
    }

    @Test
    void givenAPlayoffRound_whenRenderingItsSchedule_thenTheBytesAreReturnedAndStoredAsSchedule() throws Exception {
        // given
        var round = round();
        when(roundSchedule.generateSchedule(round)).thenReturn(PNG);

        // when
        var png = service.roundSchedule(round);

        // then
        assertThat(png).isEqualTo(PNG);
        assertThat(store.round(round.getId(), Kind.SCHEDULE)).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
    }

    @Test
    void givenRankingsChangedSince_whenRenderingTheOldOrder_thenItIsReturnedButNotStored() throws Exception {
        // given
        var sheet = new Sheet(new Season("Test Season", 2027, 1), UUID.randomUUID(), "Week 3", List.of(), "old");
        when(powerRankings.generateRankings(sheet)).thenReturn(PNG);

        // when / then
        assertThat(service.powerRankings(sheet)).isEqualTo(PNG);
        assertThat(store.powerRankings(sheet.standId())).isEmpty();
    }

    @Test
    void givenAStand_whenRenderingPowerRankings_thenTheBytesAreReturnedAndStoredUntilItsOrderChanges() throws Exception {
        // given
        var stand = UUID.randomUUID();
        var sheet = new Sheet(new Season("Test Season", 2027, 1), stand, "Week 3", List.of(), "saved");
        when(savedRankings.isCurrent(sheet)).thenReturn(true);
        when(powerRankings.generateRankings(sheet)).thenReturn(PNG);

        // when
        var png = service.powerRankings(sheet);

        // then
        assertThat(png).isEqualTo(PNG);
        assertThat(store.powerRankings(stand)).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
        service.dropPowerRankings(List.of(stand));
        assertThat(store.powerRankings(stand)).isEmpty();
    }

    @Test
    void givenTheRendererFails_whenRendering_thenNothingIsStored() throws Exception {
        // given
        var matchday = matchday();
        when(pairings.generatePairings(matchday)).thenThrow(new IOException("browser gone"));

        // when / then
        assertThatThrownBy(() -> service.matchdayPairings(matchday)).isInstanceOf(IOException.class);
        assertThat(store.matchday(matchday.getId(), Kind.MATCHUPS)).as("a failed render stores nothing").isEmpty();
    }

    @Test
    void givenARegularGroupPhase_whenRenderingStandings_thenTheGroupImagesAreReturnedAndOneCombinedImageIsStored() throws Exception {
        // given
        var season = season();
        var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 1);
        byte[] groupA = {1};
        byte[] groupB = {2};
        when(standings.generateStandingsBytes(season, phase)).thenReturn(List.of(groupA, groupB));
        when(standings.generateCombinedStandings(season, phase)).thenReturn(PNG);

        // when
        var pngs = service.standings(season, phase);

        // then
        assertThat(pngs).containsExactly(groupA, groupB);
        assertThat(store.standings(season.getId())).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
        verify(standings, times(1)).generateCombinedStandings(season, phase);
    }

    @Test
    void givenARegularLeaguePhase_whenRenderingStandings_thenItsOnlyImageIsStoredWithoutASecondRender() throws Exception {
        // given
        var season = season();
        var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 1);
        when(standings.generateStandingsBytes(season, phase)).thenReturn(List.of(PNG));

        // when
        service.standings(season, phase);

        // then
        assertThat(store.standings(season.getId())).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
        verify(standings, never()).generateCombinedStandings(any(), any());
    }

    @Test
    void givenAPlayoffPhase_whenRenderingStandings_thenNothingIsStored() throws Exception {
        // given
        var season = season();
        var phase = new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.BRACKET, 2);
        when(standings.generateStandingsBytes(season, phase)).thenReturn(List.of(PNG));

        // when
        var pngs = service.standings(season, phase);

        // then
        assertThat(pngs).containsExactly(PNG);
        assertThat(store.standings(season.getId())).as("only the regular season's standings are broadcast").isEmpty();
    }

    @Test
    void givenTheBroadcastCopyCannotBeStored_whenRendering_thenThePngIsStillReturned() throws Exception {
        // given
        var failingStore = mock(BroadcastGraphicStore.class);
        var matchday = matchday();
        when(pairings.generatePairings(matchday)).thenReturn(PNG);
        org.mockito.Mockito.doThrow(new UncheckedIOException(new IOException("disk full")))
                .when(failingStore).storeMatchday(matchday.getId(), Kind.MATCHUPS, PNG);
        var withFailingStore = new BroadcastGraphicService(pairings, matchdaySchedule, roundOverview, roundSchedule,
                powerRankings, standings, failingStore, savedRankings);

        // when
        var png = withFailingStore.matchdayPairings(matchday);

        // then
        assertThat(png).as("the download or post keeps its image when the broadcast copy fails").isEqualTo(PNG);
    }

    @Test
    void givenTheCombinedTableFailsToRender_whenRenderingGroupStandings_thenTheGroupImagesAreStillReturned() throws Exception {
        // given
        var season = season();
        var phase = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 1);
        when(standings.generateStandingsBytes(season, phase)).thenReturn(List.of(PNG));
        when(standings.generateCombinedStandings(season, phase)).thenThrow(new IOException("browser gone"));

        // when
        var pngs = service.standings(season, phase);

        // then
        assertThat(pngs).containsExactly(PNG);
        assertThat(store.standings(season.getId())).isEmpty();
    }

    private static Season season() {
        var season = new Season();
        season.setId(UUID.randomUUID());
        return season;
    }

    private static Matchday matchday() {
        var matchday = new Matchday();
        matchday.setId(UUID.randomUUID());
        return matchday;
    }

    private static PlayoffRound round() {
        var round = new PlayoffRound();
        round.setId(UUID.randomUUID());
        return round;
    }
}
