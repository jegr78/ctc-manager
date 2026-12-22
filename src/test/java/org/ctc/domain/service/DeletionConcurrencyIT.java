package org.ctc.domain.service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.TestHelper;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@CtcDevSpringBootContext
@Tag("integration")
class DeletionConcurrencyIT {
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired RaceService raceService;
    @Autowired MatchService matchService;
    @Autowired MatchdayService matchdayService;
    @Autowired PlayoffService playoffService;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired MatchdayRepository matchdays;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired PlayoffMatchupRepository matchups;
    private Team home;
    private Team away;
    private Driver homeDriver;
    private Driver awayDriver;
    private UUID seasonId;
    private UUID matchupId;
    private Race deletedLeg;
    private Race otherLeg;

    @BeforeEach
    void createMatchupWithOneScoredLeg() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        tx.executeWithoutResult(status -> {
            var season = helper.createSeason("Test Deletion " + id);
            seasonId = season.getId();
            home = helper.createTeam("Test Deletion Home " + id, "Test_DCH_" + id);
            away = helper.createTeam("Test Deletion Away " + id, "Test_DCA_" + id);
            season.addTeam(home);
            season.addTeam(away);
            seasons.saveAndFlush(season);
            homeDriver = helper.createDriver("Test_DC_" + id + "_H", "Test Deletion Home");
            awayDriver = helper.createDriver("Test_DC_" + id + "_A", "Test Deletion Away");
        });
        var playoffId = playoffService.createPlayoff(seasonId, "Test Deletion PO " + id, 2).getId();
        tx.executeWithoutResult(status -> {
            var matchup = matchups.findByRoundPlayoffId(playoffId).stream()
                    .filter(row -> row.getBracketPosition() == 0).findFirst().orElseThrow();
            matchup.setTeam1(teams.findById(home.getId()).orElseThrow());
            matchup.setTeam2(teams.findById(away.getId()).orElseThrow());
            matchupId = matchup.getId();
            deletedLeg = leg(matchup, 101, id);
            otherLeg = leg(matchup, 102, id);
        });
        raceService.saveResults(deletedLeg.getId(), results(awayDriver, homeDriver));
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(seasonId).orElseThrow());
            seasons.flush();
            drivers.deleteAllById(List.of(homeDriver.getId(), awayDriver.getId()));
            teams.deleteAllById(List.of(home.getId(), away.getId()));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"race", "match", "matchday"})
    void givenResultsOfAnotherLegSavedMeanwhile_whenTheDeletionContinues_thenTheMatchupKeepsThatLeg(String deletion) throws Exception {
        // given
        Callable<UUID> delete = switch (deletion) {
            case "race" -> () -> raceService.deleteRace(deletedLeg.getId());
            case "match" -> () -> matchService.deleteMatch(deletedLeg.getMatch().getId());
            default -> () -> matchdayService.deleteMatchday(deletedLeg.getMatchday().getId());
        };
        var saved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // when
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = workers.submit(() -> tx.execute(status -> {
                raceService.saveResults(otherLeg.getId(), results(homeDriver, awayDriver));
                saved.countDown();
                try {
                    return release.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                assertThat(saved.await(15, TimeUnit.SECONDS)).isTrue();
                var deleting = workers.submit(delete);
                assertThatThrownBy(() -> deleting.get(300, TimeUnit.MILLISECONDS))
                        .as("the deletion waits for the season").isInstanceOf(TimeoutException.class);
                release.countDown();
                assertThat(writer.get(15, TimeUnit.SECONDS)).isTrue();
                deleting.get(15, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        // then
        assertThat(races.existsById(deletedLeg.getId())).as("deleted leg").isFalse();
        var matchup = matchups.findById(matchupId).orElseThrow();
        assertThat(List.of(matchup.getHomeScore(), matchup.getAwayScore())).as("score of the remaining leg").isEqualTo(List.of(25, 19));
    }

    private Race leg(PlayoffMatchup matchup, int sortIndex, String id) {
        var matchday = matchdays.save(new Matchday(matchup.getRound().getPlayoff().getPhase(), "Test Deletion MD " + sortIndex + " " + id, sortIndex));
        var match = helper.createMatch(matchday, matchup.getTeam1(), matchup.getTeam2());
        var race = new Race();
        race.setMatchday(matchday);
        race.setMatch(match);
        race.setPlayoffMatchup(matchup);
        race = races.saveAndFlush(race);
        lineups.save(new RaceLineup(race, homeDriver, matchup.getTeam1()));
        lineups.save(new RaceLineup(race, awayDriver, matchup.getTeam2()));
        return race;
    }

    private static List<RaceService.RaceResultData> results(Driver first, Driver second) {
        return List.of(new RaceService.RaceResultData(first.getId(), first.getPsnId(), null, 1, 1, true),
                new RaceService.RaceResultData(second.getId(), second.getPsnId(), null, 2, 2, false));
    }
}
