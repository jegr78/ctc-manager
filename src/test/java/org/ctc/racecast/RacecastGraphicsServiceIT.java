package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.ctc.TestHelper;
import org.ctc.admin.service.BroadcastGraphicStore;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.FileStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastGraphicsServiceIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};

    @Autowired RacecastGraphicsService graphics;
    @Autowired BroadcastGraphicStore store;
    @Autowired FileStorageService storage;
    @Autowired RaceRepository races;
    @Autowired TestHelper helper;

    private final List<Path> written = new ArrayList<>();

    @AfterEach
    void removeWrittenFiles() throws IOException {
        for (var file : written) {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void givenNoGraphics_whenListing_thenNothing() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGfxNone");

        // when
        var available = graphics.available(fixture.race());

        // then
        assertThat(available).isEmpty();
    }

    @Test
    void givenLineupAndMatchdayMatchups_whenListing_thenLineupsThenMatchupsInOrder() throws IOException {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGfxOrder");
        store.storeMatchday(fixture.matchday().getId(), Kind.MATCHUPS, PNG);
        written.add(store.matchday(fixture.matchday().getId(), Kind.MATCHUPS).orElseThrow());
        writeRaceFile(fixture.race(), "lineup.png");

        // when
        var available = graphics.available(fixture.race());

        // then
        assertThat(available).containsExactly(RacecastGraphics.LINEUPS, RacecastGraphics.MATCHUPS);
        assertThat(graphics.file(fixture.race().getId(), RacecastGraphics.MATCHUPS))
                .contains(store.matchday(fixture.matchday().getId(), Kind.MATCHUPS).orElseThrow());
    }

    @Test
    void givenAPlayoffRace_whenListing_thenMatchupsComeFromItsRound() throws IOException {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGfxPlayoff");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_RcGfxPlayoff Playoff", 4);
        var round = playoff.getRounds().getFirst();
        var race = new Race();
        race.setMatchday(fixture.matchday());
        race.setPlayoffMatchup(round.getMatchups().getFirst());
        race = races.save(race);
        store.storeMatchday(fixture.matchday().getId(), Kind.MATCHUPS, new byte[] {1});
        written.add(store.matchday(fixture.matchday().getId(), Kind.MATCHUPS).orElseThrow());
        store.storeRound(round.getId(), Kind.MATCHUPS, PNG);
        written.add(store.round(round.getId(), Kind.MATCHUPS).orElseThrow());

        // when
        var file = graphics.file(race.getId(), RacecastGraphics.MATCHUPS);

        // then
        assertThat(graphics.available(race)).containsExactly(RacecastGraphics.MATCHUPS);
        assertThat(file).as("a playoff leg shows its round's matchups, not its matchday's")
                .contains(store.round(round.getId(), Kind.MATCHUPS).orElseThrow());
    }

    @Test
    void givenRankingsOfEarlierAndLaterStands_whenListing_thenTheNearestOneUpToTheMatchdayIsShown() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGfxRankings");
        var season = fixture.matchday().getSeason();
        var later = helper.createMatchdayInRegularPhase(season, "Test later", 99);
        keepRankings(later.getId());
        assertThat(graphics.available(fixture.race())).as("a later stand is never shown").isEmpty();
        keepRankings(season.getId());

        // when
        var preSeason = graphics.file(fixture.race().getId(), RacecastGraphics.POWER_RANKINGS);
        keepRankings(fixture.matchday().getId());
        var own = graphics.file(fixture.race().getId(), RacecastGraphics.POWER_RANKINGS);

        // then
        assertThat(preSeason).isEqualTo(store.powerRankings(season.getId())).isPresent();
        assertThat(own).isEqualTo(store.powerRankings(fixture.matchday().getId())).isPresent();
    }

    @Test
    void givenStandingsAndRankings_whenListing_thenBothAreListed() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGfxStandings");
        keepRankings(fixture.matchday().getId());
        store.storeStandings(fixture.season().getId(), PNG);
        written.add(store.standings(fixture.season().getId()).orElseThrow());

        // when / then
        assertThat(graphics.available(fixture.race())).containsExactly(RacecastGraphics.POWER_RANKINGS, RacecastGraphics.STANDINGS);
    }

    private void keepRankings(java.util.UUID stand) {
        store.storePowerRankings(stand, PNG);
        written.add(store.powerRankings(stand).orElseThrow());
    }

    @Test
    void givenAllRaceFiles_whenListing_thenEachInTheNamesOrder() throws IOException {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGfxRace");
        for (var name : List.of("lobby-settings.png", "settings.png", "lineup.png", "overlay.png")) {
            writeRaceFile(fixture.race(), name);
        }

        // when
        var available = graphics.available(fixture.race());

        // then
        assertThat(available).containsExactly(RacecastGraphics.OVERLAY, RacecastGraphics.LINEUPS,
                RacecastGraphics.RACE_INFO, RacecastGraphics.LOBBY_SETTINGS);
    }

    @Test
    void givenAnUnknownRace_whenReadingAFile_thenNothing() {
        assertThat(graphics.file(java.util.UUID.randomUUID(), RacecastGraphics.OVERLAY)).isEmpty();
    }

    private void writeRaceFile(Race race, String name) throws IOException {
        var file = storage.resolve("/uploads/races/" + race.getId() + "/" + name);
        Files.createDirectories(file.getParent());
        Files.write(file, PNG);
        written.add(file);
    }
}
