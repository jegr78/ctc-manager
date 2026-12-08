package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffRound;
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
    private BroadcastGraphicStore store;
    private BroadcastGraphicService service;

    @BeforeEach
    void setUp() {
        store = new BroadcastGraphicStore(uploads.toString());
        service = new BroadcastGraphicService(pairings, matchdaySchedule, roundOverview, roundSchedule, powerRankings, store);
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
    void givenASeasonYearAndNumber_whenRenderingPowerRankings_thenTheBytesAreReturnedAndStored() throws Exception {
        // given
        var teams = List.of(UUID.randomUUID());
        when(powerRankings.generateRankings(2027, 1, "Week 3", teams)).thenReturn(PNG);

        // when
        var png = service.powerRankings(2027, 1, "Week 3", teams);

        // then
        assertThat(png).isEqualTo(PNG);
        assertThat(store.powerRankings(2027, 1)).hasValueSatisfying(p -> assertThat(p).hasBinaryContent(PNG));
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
