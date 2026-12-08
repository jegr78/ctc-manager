package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BroadcastGraphicStoreTest {

    @TempDir
    Path uploads;

    @Test
    void givenStoredMatchups_whenReadingTheMatchday_thenTheFileHoldsThePng() throws Exception {
        // given
        var store = new BroadcastGraphicStore(uploads.toString());
        var matchday = UUID.randomUUID();

        // when
        store.storeMatchday(matchday, Kind.MATCHUPS, new byte[] {1, 2});

        // then
        assertThat(store.matchday(matchday, Kind.MATCHUPS)).hasValueSatisfying(path ->
                assertThat(path).hasBinaryContent(new byte[] {1, 2}));
        assertThat(store.matchday(matchday, Kind.SCHEDULE)).as("only the stored kind is there").isEmpty();
    }

    @Test
    void givenAStoredGraphic_whenStoringAgain_thenTheNewBytesReplaceItAndNoTemporaryFileStays() throws Exception {
        // given
        var store = new BroadcastGraphicStore(uploads.toString());
        var round = UUID.randomUUID();
        store.storeRound(round, Kind.MATCHUPS, new byte[] {1, 2});

        // when
        store.storeRound(round, Kind.MATCHUPS, new byte[] {3});

        // then
        var file = store.round(round, Kind.MATCHUPS).orElseThrow();
        assertThat(file).hasBinaryContent(new byte[] {3});
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertThat(files.map(p -> p.getFileName().toString()))
                    .as("the replacement leaves no temporary file").containsExactly("matchups.png");
        }
    }

    @Test
    void givenPowerRankingsOfAYearAndNumber_whenReadingAnotherNumber_thenNothing() {
        // given
        var store = new BroadcastGraphicStore(uploads.toString());

        // when
        store.storePowerRankings(2027, 1, new byte[] {5});

        // then
        assertThat(store.powerRankings(2027, 1)).isPresent();
        assertThat(store.powerRankings(2027, 2)).as("another season number has its own rankings").isEmpty();
    }

    @Test
    void givenStoredStandings_whenReadingTheSeason_thenTheyAreThere() {
        // given
        var store = new BroadcastGraphicStore(uploads.toString());
        var season = UUID.randomUUID();

        // when
        store.storeStandings(season, new byte[] {7});

        // then
        assertThat(store.standings(season)).hasValueSatisfying(path ->
                assertThat(path).hasBinaryContent(new byte[] {7}));
        assertThat(store.standings(UUID.randomUUID())).isEmpty();
    }
}
