package org.ctc.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.service.RaceService;
import org.ctc.domain.service.ScoringService;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LivePositionResolver.LiveSource;
import org.ctc.live.LiveScoreService.Row;
import org.ctc.racecast.RacecastQualifyingMemory;
import org.ctc.racecast.RacecastReference;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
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
class LiveScoreServiceIT {

    @Autowired LiveScoreService live;
    @Autowired LiveEntryService entries;
    @Autowired LiveTelemetryMemory telemetry;
    @Autowired RacecastQualifyingMemory qualifying;
    @Autowired RaceService raceService;
    @Autowired org.ctc.domain.service.SeasonManagementService seasonManagement;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceResultRepository results;
    @Autowired TestHelper helper;
    @Autowired ScoringService scoring;
    @Autowired PublicBoardService publicBoards;
    @Autowired TeamRepository teams;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired EntityManagerFactory entityManagerFactory;
    @PersistenceContext EntityManager entityManager;

    RacecastReference reference;
    Race first;
    Race second;
    Driver home1;
    Driver home2;
    Driver away1;
    Driver away2;
    String homeShort;
    String awayShort;
    java.util.UUID homeId;
    java.util.UUID awayId;

    @BeforeEach
    void pairing() {
        var fixture = helper.createFullSeasonFixture("Test_LiveScore");
        reference = RacecastReference.match(fixture.match().getId());
        homeShort = fixture.homeTeam().getShortName();
        awayShort = fixture.awayTeam().getShortName();
        homeId = fixture.homeTeam().getId();
        awayId = fixture.awayTeam().getId();
        first = fixture.race();
        first.setDateTime(Instant.parse("2026-12-01T20:00:00Z"));
        second = helper.createRace(fixture.matchday(), fixture.match());
        second.setHomeTeamOverride(fixture.awayTeam());
        second.setAwayTeamOverride(fixture.homeTeam());
        second.setDateTime(Instant.parse("2026-12-08T20:00:00Z"));
        races.save(first);
        races.save(second);
        fixture.match().getRaces().add(first);
        fixture.match().getRaces().add(second);
        home1 = helper.createDriver("Test_LiveScore_H1", "H1");
        home2 = helper.createDriver("Test_LiveScore_H2", "H2");
        away1 = helper.createDriver("Test_LiveScore_A1", "A1");
        away2 = helper.createDriver("Test_LiveScore_A2", "A2");
        lineups.save(new RaceLineup(first, home1, fixture.homeTeam()));
        lineups.save(new RaceLineup(first, home2, fixture.homeTeam()));
        helper.createSeasonDriver(fixture.season(), away1, fixture.awayTeam());
        helper.createSeasonDriver(fixture.season(), away2, fixture.awayTeam());
        lineups.save(new RaceLineup(second, home1, fixture.homeTeam()));
        lineups.save(new RaceLineup(second, away1, fixture.awayTeam()));
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenTelemetryAndOneManualDriver_whenReadingLeg_thenPointsEqualProvisionalLegTotals() {
        // given
        entries.save(first.getId(), 0, LiveMode.TELEMETRY, List.of(new LiveEntryRow(home2.getId(), 3, null, false)));
        qualifying.remember(reference.value(), first.getId(),
                Map.of(away1.getId(), 1, home1.getId(), 2, home2.getId(), 3, away2.getId(), 4));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2, home2.getId(), 3, away2.getId(), 4),
                Set.of(home2.getId()), away1.getId());
        entityManager.flush();
        entityManager.clear();

        // when
        var view = live.leg(first.getId());

        // then
        assertThat(view.saved()).isFalse();
        assertThat(view.mode()).isEqualTo(LiveMode.TELEMETRY);
        assertThat(view.revision()).isEqualTo(1);
        assertThat(view.updatedAt()).isNotNull();
        assertThat(view.telemetry()).as("the leg carries its telemetry snapshot").isNotNull();
        assertThat(view.warnings()).isEmpty();
        assertThat(view.rows()).extracting(Row::psnId, Row::position, Row::source, Row::qualiPosition, Row::fastestLap, Row::points)
                .as("H1 20+2, A1 17+3+2 (fastest lap), H2 14+1 from its manual entry, A2 12")
                .containsExactly(
                        tuple("Test_LiveScore_H1", 1, LiveSource.TELEMETRY, 2, false, 22),
                        tuple("Test_LiveScore_A1", 2, LiveSource.TELEMETRY, 1, true, 22),
                        tuple("Test_LiveScore_H2", 3, LiveSource.NO_SENDER, 3, false, 15),
                        tuple("Test_LiveScore_A2", 4, LiveSource.TELEMETRY, 4, false, 12));
        assertThat(view.rows().get(2).entered()).as("a driver without a sender shows the entered position").isEqualTo(3);
        assertThat(view.legPoints()).as("leg points in the match's home/away order").containsExactly(37, 34);
        assertThat(view.rows()).extracting(Row::teamShortName)
                .containsExactly(homeShort, awayShort, homeShort, awayShort);
        assertThat(sumFor(view.rows(), homeShort)).as("home rows add up to the home leg points").isEqualTo(37);
        assertThat(sumFor(view.rows(), awayShort)).as("away rows add up to the away leg points").isEqualTo(34);
    }

    @Test
    void givenAPlayoffMatchupWhoseSecondTeamStarts_whenReadingTheBoards_thenItComesFirstInEveryRaceAndTheTotal() {
        // given
        var stored = races.findById(first.getId()).orElseThrow();
        var playoff = helper.createPlayoffInPhase(stored.getMatchday().getSeason(), "Test_LiveScore Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(stored.getAwayTeam());
        matchup.setTeam2(stored.getHomeTeam());
        for (var race : List.of(stored, races.findById(second.getId()).orElseThrow())) {
            race.setMatch(null);
            race.setPlayoffMatchup(matchup);
            race.seatPlayoffTeams(race.getId().equals(first.getId()));
        }
        raceService.saveResults(first.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 1, 1, true),
                new RaceService.RaceResultData(away1.getId(), away1.getPsnId(), null, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();
        telemetry.remember(second.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), null);

        // when
        var playoffReference = RacecastReference.playoff(matchup.getId());
        var board = live.board(playoffReference).orElseThrow();
        var shown = publicBoards.board(playoffReference).orElseThrow();

        // then
        assertThat(List.of(board.first().id(), board.second().id())).containsExactly(homeId, awayId);
        assertThat(board.legs()).extracting(leg -> leg.legPoints()[0] > leg.legPoints()[1])
                .as("the team of the winner comes first in the saved and in the live race").containsExactly(true, true);
        assertThat(board.total()[0]).isEqualTo(board.legs().getFirst().legPoints()[0] + board.legs().getLast().legPoints()[0]);
        assertThat(board.title()).endsWith(homeShort + " vs " + awayShort);
        assertThat(List.of(shown.first().shortName(), shown.second().shortName())).containsExactly(homeShort, awayShort);
    }

    @Test
    void givenReplacedHomeTeamWithoutLineup_whenEnteringPositions_thenItsSuccessorsDriverScoresForTheHomeTeam() {
        // given
        lineups.deleteAll(lineups.findByRaceId(first.getId()));
        var season = races.findById(first.getId()).orElseThrow().getMatchday().getSeason();
        var successor = helper.createTeam("Test LiveScore Successor", "T-LSS");
        seasonManagement.replaceTeam(season.getId(), homeId, successor.getId(), java.time.LocalDate.of(2026, 1, 1));
        var joined = helper.createDriver("Test_LiveScore_S1", "S1");
        helper.createSeasonDriver(season, joined, successor);
        entityManager.flush();
        entityManager.clear();

        // when
        entries.save(first.getId(), 0, LiveMode.MANUAL, List.of(new LiveEntryRow(joined.getId(), 1, 1, true),
                new LiveEntryRow(away1.getId(), 2, 2, false), new LiveEntryRow(away2.getId(), 3, 3, false)));
        entityManager.flush();
        entityManager.clear();
        var view = live.leg(first.getId());

        // then
        assertThat(view.rows()).extracting(Row::psnId, Row::teamShortName, Row::points)
                .containsExactly(tuple("Test_LiveScore_S1", homeShort, 25), tuple("Test_LiveScore_A1", awayShort, 19), tuple("Test_LiveScore_A2", awayShort, 15));
        assertThat(view.legPoints()).containsExactly(25, 34);
    }

    @Test
    void givenOnlyQualifyingPositions_whenReadingLeg_thenQualifyingPointsCount() {
        // given
        qualifying.remember(reference.value(), first.getId(),
                Map.of(away1.getId(), 1, home1.getId(), 2, home2.getId(), 3, away2.getId(), 4));

        // when
        var view = live.leg(first.getId());

        // then
        assertThat(view.rows()).extracting(Row::position).as("nobody has a race position yet").containsOnlyNulls();
        assertThat(view.rows()).extracting(Row::psnId, Row::qualiPosition, Row::points)
                .as("qualifying points 3, 2, 1 before the race starts")
                .containsExactlyInAnyOrder(
                        tuple("Test_LiveScore_A1", 1, 3),
                        tuple("Test_LiveScore_H1", 2, 2),
                        tuple("Test_LiveScore_H2", 3, 1),
                        tuple("Test_LiveScore_A2", 4, 0));
        assertThat(view.legPoints()).as("H1 2 + H2 1, A1 3").containsExactly(3, 3);
    }

    @Test
    void givenStaleDriversAndManualEntries_whenReadingLeg_thenManualPositionWinsPerDriver() {
        // given
        entries.save(first.getId(), 0, LiveMode.TELEMETRY, List.of(
                new LiveEntryRow(home2.getId(), 4, null, false), new LiveEntryRow(away2.getId(), 3, null, false)));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2, home2.getId(), 3, away2.getId(), 4),
                Set.of(), null, Instant.now().minusSeconds(60));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1), Set.of(), null);
        entityManager.flush();
        entityManager.clear();

        // when
        var view = live.leg(first.getId());

        // then
        assertThat(view.telemetry().staleDrivers()).as("staleness counts per driver; H1 sent a fresh row")
                .containsExactlyInAnyOrder(away1.getId(), home2.getId(), away2.getId());
        assertThat(view.telemetry().stale()).as("one fresh driver keeps the telemetry fresh").isFalse();
        assertThat(view.rows()).extracting(Row::psnId, Row::position, Row::source)
                .as("entries replace stale telemetry; drivers without entry keep their last telemetry position")
                .containsExactly(
                        tuple("Test_LiveScore_H1", 1, LiveSource.TELEMETRY),
                        tuple("Test_LiveScore_A1", 2, LiveSource.TELEMETRY),
                        tuple("Test_LiveScore_A2", 3, LiveSource.NO_SENDER),
                        tuple("Test_LiveScore_H2", 4, LiveSource.NO_SENDER));
    }

    @Test
    void givenManualModeWithStoredPositionsAndTelemetry_whenReadingLeg_thenOnlyManualPositionsScore() {
        // given
        entries.save(first.getId(), 0, LiveMode.MANUAL, List.of(
                new LiveEntryRow(away1.getId(), 1, null, false), new LiveEntryRow(home1.getId(), 2, null, true)));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2, home2.getId(), 3, away2.getId(), 4),
                Set.of(), away1.getId());
        entityManager.flush();
        entityManager.clear();
        var leg = races.findById(first.getId()).orElseThrow();
        int[] expected = scoring.provisionalLegTotals(leg, homeId, awayId, List.of(
                new RaceResult(leg, entityManager.find(Driver.class, away1.getId()), 1, 0, false),
                new RaceResult(leg, entityManager.find(Driver.class, home1.getId()), 2, 0, true)));

        // when
        var view = live.leg(first.getId());

        // then
        assertThat(view.rows()).extracting(Row::psnId, Row::position, Row::source, Row::fastestLap)
                .as("manual mode ignores every telemetry position and the telemetry fastest lap")
                .containsExactlyInAnyOrder(
                        tuple("Test_LiveScore_A1", 1, LiveSource.MANUAL, false),
                        tuple("Test_LiveScore_H1", 2, LiveSource.MANUAL, true),
                        tuple("Test_LiveScore_H2", null, LiveSource.MANUAL, false),
                        tuple("Test_LiveScore_A2", null, LiveSource.MANUAL, false));
        assertThat(view.legPoints()).as("leg points equal provisionalLegTotals of the manual positions only")
                .containsExactly(expected);
        assertThat(view.legPoints()).as("H1 17+2 for P2 and the fastest lap, A1 20 for P1").containsExactly(19, 20);
    }

    @Test
    void givenManualFastestLapAndTelemetryFastest_whenReadingLeg_thenManualHolderGetsFastestLap() {
        // given
        entries.save(first.getId(), 0, LiveMode.TELEMETRY, List.of(new LiveEntryRow(home1.getId(), null, null, true)));
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2, home2.getId(), 3, away2.getId(), 4),
                Set.of(), away1.getId());
        entityManager.flush();
        entityManager.clear();

        // when
        var view = live.leg(first.getId());

        // then
        assertThat(view.rows()).filteredOn(Row::fastestLap).extracting(Row::psnId)
                .as("the manual flag wins over telemetry, and only one driver holds the fastest lap")
                .containsExactly("Test_LiveScore_H1");
        assertThat(view.rows().getFirst().points()).as("H1 scores 20 for the win and 2 for the fastest lap").isEqualTo(22);
        assertThat(view.legPoints()).as("H1 22 + H2 14, A1 17 + A2 12").containsExactly(36, 29);
    }

    @Test
    void givenFirstLegSaved_whenReadingBoard_thenFirstLegSavedAndTotalAddsLivePoints() {
        // given
        telemetry.remember(second.getId(), Map.of(away1.getId(), 1, home1.getId(), 2), Set.of(), null);
        telemetry.remember(first.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), null);
        raceService.saveResults(first.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 1, 1, true),
                new RaceService.RaceResultData(away1.getId(), away1.getPsnId(), null, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();

        // when
        var board = live.board(reference).orElseThrow();

        // then
        assertThat(board.first().shortName()).isEqualTo(homeShort);
        assertThat(board.second().shortName()).isEqualTo(awayShort);
        assertThat(board.legs()).extracting(LiveScoreService.LegView::raceId).containsExactly(first.getId(), second.getId());
        var saved = board.legs().getFirst();
        assertThat(saved.saved()).isTrue();
        assertThat(saved.legPoints()).as("leg 1 stored: H1 20+3+2, A1 17+2").containsExactly(25, 19);
        assertThat(saved.rows()).extracting(Row::psnId, Row::position, Row::points)
                .containsExactly(tuple("Test_LiveScore_H1", 1, 25),
                        tuple("Test_LiveScore_A1", 2, 19));
        var current = board.legs().get(1);
        assertThat(current.saved()).isFalse();
        assertThat(current.legPoints()).as("leg 2 live: A1 wins 20, H1 17, in the match's order despite the swapped home")
                .containsExactly(17, 20);
        assertThat(board.total()).as("stored leg 1 plus live leg 2").containsExactly(42, 39);
        assertThat(board.currentLeg()).as("a saved leg's leftover telemetry does not make it current").isEqualTo(second.getId());
        assertThat(board.allSaved()).isFalse();
    }

    @Test
    void givenPsnIdChosenForTheMatch_whenReadingBoard_thenSavedAndLiveLegsShowIt() {
        // given
        for (var leg : List.of(first, second)) {
            lineups.findByRaceIdAndDriverId(leg.getId(), home1.getId()).orElseThrow().setPsnId("Test_LiveScore_Former");
        }
        telemetry.remember(second.getId(), Map.of(home1.getId(), 1), Set.of(), null);
        raceService.saveResults(first.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 1, 1, true)));
        entityManager.flush();
        entityManager.clear();

        // when
        var board = live.board(reference).orElseThrow();

        // then
        assertThat(board.legs()).allSatisfy(leg -> assertThat(leg.rows()).extracting(Row::psnId)
                .contains("Test_LiveScore_Former").doesNotContain("Test_LiveScore_H1"));
    }

    @Test
    void givenSavedLeg_whenReadingBoard_thenQueriesDoNotGrowWithItsResults() {
        // given
        saveFirstLeg(home1, away1);
        long withTwoResults = queriesOfOneBoardRead();
        saveFirstLeg(home1, away1, home2, away2);

        // when
        long withFourResults = queriesOfOneBoardRead();

        // then
        assertThat(live.board(reference).orElseThrow().legs().getFirst().rows()).hasSize(4);
        assertThat(withFourResults).as("two more stored results cost no further queries").isEqualTo(withTwoResults);
    }

    @Test
    void givenSeasonColourOverride_whenReadingPublicBoard_thenOverrideReplacesTeamColour() {
        // given
        var home = teams.findById(homeId).orElseThrow();
        var away = teams.findById(awayId).orElseThrow();
        home.setPrimaryColor("#111111");
        away.setPrimaryColor("#222222");
        var season = races.findById(first.getId()).orElseThrow().getMatchday().getSeason();
        var homeInSeason = seasonTeams.findBySeasonIdAndTeamId(season.getId(), homeId)
                .orElseGet(() -> new SeasonTeam(season, home));
        homeInSeason.setPrimaryColor("#abcdef");
        seasonTeams.save(homeInSeason);
        entityManager.flush();
        entityManager.clear();

        // when
        var board = publicBoards.board(reference).orElseThrow();

        // then
        assertThat(board.first().color()).as("the season's colour override").isEqualTo("#abcdef");
        assertThat(board.second().color()).as("the team colour without an override").isEqualTo("#222222");
        assertThat(board.current().rows()).filteredOn(row -> row.team().equals(homeShort))
                .extracting(PublicBoard.Row::color).as("driver rows use the same colour").containsOnly("#abcdef");
    }

    @Test
    void givenNoStateAndNoTelemetry_whenReadingBoard_thenCurrentLegIsFirstUnsaved() {
        // given
        raceService.saveResults(first.getId(), List.of(
                new RaceService.RaceResultData(home1.getId(), home1.getPsnId(), null, 1, 1, false)));
        entityManager.flush();
        entityManager.clear();

        // when
        var board = live.board(reference).orElseThrow();

        // then
        assertThat(board.currentLeg()).isEqualTo(second.getId());
        var open = board.legs().get(1);
        assertThat(open.mode()).as("without stored state the leg reads telemetry").isEqualTo(LiveMode.TELEMETRY);
        assertThat(open.revision()).isZero();
        assertThat(open.telemetry()).isNull();
        assertThat(open.rows()).extracting(Row::position).as("nobody is placed yet").containsOnlyNulls();
        assertThat(open.rows()).extracting(Row::points).containsOnly(0);
        assertThat(open.legPoints()).containsExactly(0, 0);
    }

    @Test
    void givenLiveRead_whenFinished_thenNoRaceResultWritten() {
        // given
        entries.save(first.getId(), 0, LiveMode.MANUAL, List.of(new LiveEntryRow(home1.getId(), 1, 1, true)));
        telemetry.remember(second.getId(), Map.of(home1.getId(), 1, away1.getId(), 2), Set.of(), home1.getId());
        entityManager.flush();
        entityManager.clear();
        long before = results.count();

        // when
        live.leg(first.getId());
        live.board(reference);
        entityManager.flush();

        // then
        assertThat(results.count()).as("a live read never stores results").isEqualTo(before);
        assertThat(races.findById(first.getId()).orElseThrow().getResults()).isEmpty();
        assertThat(entries.stored(first.getId()).orElseThrow().revision()).as("a live read keeps the stored state").isEqualTo(1);
    }

    private static int sumFor(List<Row> rows, String team) {
        return rows.stream().filter(row -> team.equals(row.teamShortName())).mapToInt(Row::points).sum();
    }

    private void saveFirstLeg(Driver... classified) {
        var data = new ArrayList<RaceService.RaceResultData>();
        for (var driver : classified) {
            int position = data.size() + 1;
            data.add(new RaceService.RaceResultData(driver.getId(), driver.getPsnId(), null, position, position, false));
        }
        raceService.saveResults(first.getId(), data);
        entityManager.flush();
    }

    private long queriesOfOneBoardRead() {
        entityManager.clear();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            live.board(reference).orElseThrow();
            return statistics.getQueryExecutionCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }
}
