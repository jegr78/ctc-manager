package org.ctc.domain.service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

@CtcDevSpringBootContext
@Tag("integration")
class ScoreConcurrencyIT {
    @Autowired TestHelper helper;
    @Autowired RaceService raceService;
    @Autowired DriverService driverService;
    @Autowired RosterService roster;
    @Autowired MatchService matchService;
    @Autowired RaceRepository races;
    @Autowired MatchRepository matches;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired RaceLineupRepository lineups;
    @Autowired SeasonDriverRepository registrations;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean ScoringService scoring;
    TransactionTemplate tx;
    TestHelper.SeasonFixture graph;
    UUID secondRace;
    UUID homeDriver;
    UUID awayDriver;
    Team club;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            var suffix = UUID.randomUUID().toString().substring(0, 8);
            graph = helper.createFullSeasonFixture("TSC" + suffix);
            var second = new Race();
            second.setMatchday(graph.matchday());
            second.setMatch(graph.match());
            secondRace = races.saveAndFlush(second).getId();
            homeDriver = drivers.save(new Driver("TSC_H_" + suffix, "Test Home")).getId();
            awayDriver = drivers.save(new Driver("TSC_A_" + suffix, "Test Away")).getId();
            for (var race : List.of(graph.race(), second)) {
                lineups.save(new RaceLineup(race, drivers.findById(homeDriver).orElseThrow(), graph.homeTeam()));
                lineups.save(new RaceLineup(race, drivers.findById(awayDriver).orElseThrow(), graph.awayTeam()));
                raceService.saveResults(race.getId(), result(1, 2));
            }
        });
    }

    @AfterEach
    void cleanUp() {
        if (graph == null) return;
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(graph.season().getId()).orElseThrow());
            seasons.flush();
            drivers.deleteAllById(List.of(homeDriver, awayDriver));
            teams.deleteAllById(List.of(graph.homeTeam().getId(), graph.awayTeam().getId()));
            if (club != null) teams.deleteById(club.getId());
        });
    }

    @Test
    void givenTwoLegsEditedConcurrently_whenBothCommit_thenTheAggregateContainsBothChanges() throws Exception {
        // given
        var firstSaved = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var secondAggregating = new CountDownLatch(1);
        doAnswer(call -> {
            if (Thread.currentThread().getName().equals("score-second")) secondAggregating.countDown();
            return call.callRealMethod();
        }).when(scoring).aggregateMatchScores(any());
        // when
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> tx.execute(status -> {
                raceService.saveResults(graph.race().getId(), result(3, 4));
                firstSaved.countDown();
                await(releaseFirst);
                return true;
            }));
            try {
                assertThat(firstSaved.await(10, TimeUnit.SECONDS)).isTrue();
                var second = workers.submit(() -> {
                    Thread.currentThread().setName("score-second");
                    secondStarted.countDown();
                    try {
                        raceService.saveResults(secondRace, result(5, 6));
                        return (BusinessRuleException) null;
                    } catch (BusinessRuleException rejected) {
                        return rejected;
                    }
                });
                assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(secondAggregating.await(300, TimeUnit.MILLISECONDS))
                        .as("the second writer waits before reading any score sources").isFalse();
                releaseFirst.countDown();
                assertThat(first.get(15, TimeUnit.SECONDS)).isTrue();
                var rejected = second.get(15, TimeUnit.SECONDS);
                if (rejected != null) {
                    assertThat(snapshotConflict(rejected)).as("only MariaDB's stale-snapshot rejection is retryable").isTrue();
                    tx.executeWithoutResult(status -> assertThat(races.findById(secondRace).orElseThrow().getResults())
                            .extracting(row -> row.getPosition()).containsExactly(1, 2));
                    raceService.saveResults(secondRace, result(5, 6));
                }
            } finally {
                releaseFirst.countDown();
            }
        }
        // then
        tx.executeWithoutResult(status -> {
            var legs = races.findByMatchId(graph.match().getId());
            var expectedHome = legs.stream().flatMap(race -> race.getResults().stream())
                    .filter(row -> row.getDriver().getId().equals(homeDriver)).mapToInt(row -> row.getPointsTotal()).sum();
            var expectedAway = legs.stream().flatMap(race -> race.getResults().stream())
                    .filter(row -> row.getDriver().getId().equals(awayDriver)).mapToInt(row -> row.getPointsTotal()).sum();
            var stored = matches.findById(graph.match().getId()).orElseThrow();
            assertThat(stored.getHomeScore()).isEqualTo(expectedHome);
            assertThat(stored.getAwayScore()).isEqualTo(expectedAway);
        });
    }

    @Test
    void givenResultsSavedWhileADriverMovesToASisterTeam_whenBothCommit_thenTheRaceKeepsTheOldTeam() throws Exception {
        // given
        tx.executeWithoutResult(status -> {
            club = helper.createTeam("Test Score Club " + graph.homeTeam().getShortName(), "C_" + graph.homeTeam().getShortName());
            for (var side : List.of(graph.homeTeam(), graph.awayTeam())) {
                teams.findById(side.getId()).orElseThrow().setParentTeam(club);
            }
            registerHomeDriver();
            clearResults(secondRace);
        });
        // when
        moveHomeDriverWhileResultsAreSaved(false).get();
        // then
        tx.executeWithoutResult(status -> assertThat(lineups.findByRaceIdAndDriverId(secondRace, homeDriver)).get()
                .satisfies(row -> assertThat(row.getTeam().getId()).as("team of the race scored before the transfer")
                        .isEqualTo(graph.homeTeam().getId())));
    }

    @Test
    void givenFirstResultsSavedWhileADriverMovesToTheOpponent_whenTheMoveContinues_thenItSeesThemAndRejects() throws Exception {
        // given
        tx.executeWithoutResult(status -> {
            registerHomeDriver();
            clearResults(graph.race().getId());
            clearResults(secondRace);
        });
        // when
        var move = moveHomeDriverWhileResultsAreSaved(true);
        // then
        assertThatThrownBy(move::get).hasCauseInstanceOf(BusinessRuleException.class).hasMessageContaining("already raced for");
        assertThat(registrations.findBySeasonIdAndTeamId(graph.season().getId(), graph.homeTeam().getId()))
                .as("the registration stays").hasSize(1);
    }

    @Test
    void givenFirstResultsSavedWhileADriverIsRemoved_whenTheRemovalContinues_thenItSeesThemAndRejects() throws Exception {
        // given
        tx.executeWithoutResult(status -> {
            registerHomeDriver();
            clearResults(graph.race().getId());
            clearResults(secondRace);
        });
        // when
        var removal = writeWhileResultsAreSaved(secondRace, result(3, 4), () -> roster.removeFromSeason(homeDriver,
                graph.season().getId(), RosterService.Removal.DEREGISTER));
        // then
        assertThatThrownBy(removal::get).hasCauseInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("changed. Check again what a removal does");
        assertThat(registrations.findBySeasonIdAndDriverId(graph.season().getId(), homeDriver)).get()
                .satisfies(row -> assertThat(row.isInRoster()).as("the registration stays").isTrue());
    }

    @Test
    void givenADriverFieldedForBothTeams_whenBothRacesAreScoredConcurrently_thenOnlyTheFirstResultIsStored() throws Exception {
        // given
        tx.executeWithoutResult(status -> {
            List.of(graph.race().getId(), secondRace).forEach(raceId -> raceService.saveResults(raceId, List.of()));
            lineups.findByRaceIdAndDriverId(secondRace, homeDriver).orElseThrow().setTeam(graph.awayTeam());
        });
        var start = result(1, 2).subList(0, 1);
        // when
        var second = writeWhileResultsAreSaved(graph.race().getId(), start, () -> raceService.saveResults(secondRace, start));
        // then
        assertThatThrownBy(second::get).hasCauseInstanceOf(BusinessRuleException.class).hasMessageContaining("already raced for");
        tx.executeWithoutResult(status -> assertThat(races.findByMatchId(graph.match().getId()).stream()
                .flatMap(race -> race.getResults().stream()).map(row -> row.getRace().getId()).toList())
                .as("the scored races").containsExactly(graph.race().getId()));
    }

    private void registerHomeDriver() {
        helper.createSeasonDriver(seasons.findById(graph.season().getId()).orElseThrow(),
                drivers.findById(homeDriver).orElseThrow(), graph.homeTeam());
    }

    private void clearResults(UUID raceId) {
        raceService.saveResults(raceId, List.of());
        lineups.deleteAll(lineups.findByRaceId(raceId));
    }

    /** The finished move to the away team, which had to wait for the results of the second race. */
    private Future<String> moveHomeDriverWhileResultsAreSaved(boolean confirmed) throws Exception {
        return writeWhileResultsAreSaved(secondRace, result(3, 4), () -> driverService.assignToSeason(homeDriver,
                graph.season().getId(), graph.awayTeam().getId(), confirmed));
    }

    /** The finished write, which had to wait for the results of the race. */
    private Future<String> writeWhileResultsAreSaved(UUID raceId, List<RaceService.RaceResultData> rows, Callable<String> write)
            throws Exception {
        var resultsSaved = new CountDownLatch(1);
        var releaseResults = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = workers.submit(() -> tx.execute(status -> {
                raceService.saveResults(raceId, rows);
                resultsSaved.countDown();
                await(releaseResults);
                return true;
            }));
            try {
                assertThat(resultsSaved.await(10, TimeUnit.SECONDS)).isTrue();
                var waiting = workers.submit(write);
                assertThatThrownBy(() -> waiting.get(300, TimeUnit.MILLISECONDS))
                        .as("the write waits for the results").isInstanceOf(TimeoutException.class);
                releaseResults.countDown();
                assertThat(results.get(15, TimeUnit.SECONDS)).isTrue();
                return waiting;
            } finally {
                releaseResults.countDown();
            }
        }
    }

    @Test
    void givenResultsEqualToTheQuickScoreSavedMeanwhile_whenTheScoreIsCleared_thenItSeesThemAndRejects() throws Exception {
        assertRejectedAfterEqualResults(() -> matchService.clearScore(graph.match().getId()), "This score comes from driver results");
    }

    @Test
    void givenResultsEqualToTheQuickScoreSavedMeanwhile_whenAnotherQuickScoreIsEntered_thenItSeesThemAndRejects() throws Exception {
        assertRejectedAfterEqualResults(() -> raceService.quickScore(graph.race().getId(), 99, 1), "This match has driver results");
    }

    /** Equal totals leave the match row untouched, so only the new result rows tell the waiting writer. */
    private void assertRejectedAfterEqualResults(Runnable write, String reason) throws Exception {
        // given
        var score = tx.execute(status -> {
            raceService.saveResults(secondRace, List.of());
            var match = matches.findById(graph.match().getId()).orElseThrow();
            return List.of(match.getHomeScore(), match.getAwayScore());
        });
        tx.executeWithoutResult(status -> raceService.saveResults(graph.race().getId(), List.of()));
        raceService.quickScore(graph.race().getId(), score.getFirst(), score.getLast());
        var resultsSaved = new CountDownLatch(1);
        var releaseResults = new CountDownLatch(1);
        // when
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = workers.submit(() -> tx.execute(status -> {
                raceService.saveResults(graph.race().getId(), result(1, 2));
                resultsSaved.countDown();
                await(releaseResults);
                return true;
            }));
            try {
                assertThat(resultsSaved.await(10, TimeUnit.SECONDS)).isTrue();
                var writer = workers.submit(write);
                assertThatThrownBy(() -> writer.get(300, TimeUnit.MILLISECONDS))
                        .as("the writer waits for the results").isInstanceOf(TimeoutException.class);
                releaseResults.countDown();
                assertThat(results.get(15, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> writer.get(15, TimeUnit.SECONDS)).as("the waiting write")
                        .hasCauseInstanceOf(BusinessRuleException.class).hasMessageContaining(reason);
            } finally {
                releaseResults.countDown();
            }
        }
        // then
        var stored = matches.findById(graph.match().getId()).orElseThrow();
        assertThat(List.of(stored.getHomeScore(), stored.getAwayScore())).as("the score of the recorded results").isEqualTo(score);
    }

    private List<RaceService.RaceResultData> result(int home, int away) {
        return List.of(new RaceService.RaceResultData(homeDriver, null, null, home, home, false),
                new RaceService.RaceResultData(awayDriver, null, null, away, away, false));
    }

    private static boolean snapshotConflict(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && sql.getErrorCode() == 1020) return true;
        }
        return false;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Writer was not released");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }
}
