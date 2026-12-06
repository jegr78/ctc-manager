package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.ctc.TestHelper;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.WidgetValue;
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
class RacecastLiveServiceIT {

    @Autowired RacecastLiveService live;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceResultRepository results;
    @Autowired DriverRepository drivers;
    @Autowired RaceService raceService;
    @Autowired org.ctc.domain.repository.RaceRepository races;
    @Autowired org.ctc.domain.repository.PlayoffMatchupRepository matchups;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;

    String ref;
    Race leg;

    @BeforeEach
    void pairing() {
        var fixture = helper.createFullSeasonFixture("Test_RcLive");
        leg = fixture.race();
        fixture.match().getRaces().add(leg);
        ref = RacecastReference.match(fixture.match().getId()).value();
        for (var name : List.of("Test_RcLive_H1", "Test_RcLive_H2")) {
            lineups.save(new RaceLineup(leg, helper.createDriver(name, name), fixture.homeTeam()));
        }
        for (var name : List.of("Test_RcLive_A1", "Test_RcLive_A2")) {
            helper.createSeasonDriver(fixture.season(), helper.createDriver(name, name), fixture.awayTeam());
        }
        helper.createDriver("Test_RcLive_Outsider", "Test_RcLive_Outsider");
        entityManager.flush();
        entityManager.clear();
        leg = races.findById(leg.getId()).orElseThrow();
    }

    @Test
    void givenRaceAfterQualifying_whenScoringLive_thenTeamsGetRaceQualifyingAndFastestLapPoints() {
        // given
        live.live(state("qualifying", null, row(1, "a1", "Test_RcLive_A1"), row(2, "h1", "test_rclive_h1"),
                row(3, "h2", "Test_RcLive_H2"), row(4, "a2", "Test_RcLive_A2")));

        // when
        var answer = live.live(state("race", new LiveState.Lap("a1", "Test_RcLive_A1"),
                row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1"), row(3, "h2", "Test_RcLive_H2"),
                row(4, "a2", "Test_RcLive_A2")));

        // then
        assertThat(answer.v()).isEqualTo(1);
        assertThat(score(answer.widgets().get("live-score")))
                .as("home 20+2 and 14+1, away 17+3+2 (fastest lap) and 12; the away team counts through its season drivers")
                .containsExactly("Test_RcLive_HOM=37", "Test_RcLive_AWY=34");
        assertThat(answer.widgets().get("live-score").provisional()).as("the widget shows no provisional marker").isNull();
    }

    @Test
    void givenSecondLegWithSwappedHomeAndStoredFirstLeg_whenScoringLive_thenAlternateLegAndTotalInMatchOrder() {
        // given
        var home = leg.getMatch().getHomeTeam();
        var away = leg.getMatch().getAwayTeam();
        leg.setDateTime(java.time.LocalDateTime.of(2026, 12, 1, 20, 0));
        var second = helper.createRace(leg.getMatchday(), leg.getMatch());
        second.setHomeTeamOverride(away);
        second.setAwayTeamOverride(home);
        second.setDateTime(java.time.LocalDateTime.of(2026, 12, 8, 20, 0));
        races.save(second);
        var h1 = drivers.findByPsnId("Test_RcLive_H1").orElseThrow();
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        lineups.save(new RaceLineup(second, h1, home));
        lineups.save(new RaceLineup(second, a1, away));
        raceService.saveResults(leg.getId(), List.of(
                new RaceService.RaceResultData(h1.getId(), h1.getPsnId(), null, 1, 1, true),
                new RaceService.RaceResultData(a1.getId(), a1.getPsnId(), null, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();
        var body = new LiveState(1, ref, second.getId().toString(), "race",
                List.of(row(1, "a1", "Test_RcLive_A1"), row(2, "h1", "Test_RcLive_H1")), null);

        // when
        var legView = live.live(body, java.time.Instant.ofEpochSecond(0));
        var totalView = live.live(body, java.time.Instant.ofEpochSecond(8));

        // then
        assertThat(score(legView.widgets().get("live-score")))
                .as("leg 2 live: A1 wins 20, H1 second 17, still in the match's home/away order")
                .containsExactly("Test_RcLive_HOM · Leg 2=17", "Test_RcLive_AWY · Leg 2=20");
        assertThat(score(totalView.widgets().get("live-score")))
                .as("leg 1 stored 25 (20+3+2) to 19 (17+2), plus leg 2 live")
                .containsExactly("Test_RcLive_HOM · Total=42", "Test_RcLive_AWY · Total=39");
    }

    @Test
    void givenQualifying_whenScoringLive_thenOnlyQualifyingPointsCount() {
        // when
        var answer = live.live(state("qualifying", null, row(1, "a1", "Test_RcLive_A1"), row(2, "h1", "Test_RcLive_H1"),
                row(3, "h2", "Test_RcLive_H2"), row(4, "a2", "Test_RcLive_A2")));

        // then
        assertThat(score(answer.widgets().get("live-score"))).as("qualifying points 3, 2 and 1 only")
                .containsExactly("Test_RcLive_HOM=3", "Test_RcLive_AWY=3");
    }

    @Test
    void givenUnmatchedFuzzyAndOutsideDrivers_whenScoringLive_thenTheyCountForNobodyAndNothingIsWritten() {
        // given
        long driverCount = drivers.count();

        // when
        var answer = live.live(state("race", new LiveState.Lap("x", "Test_RcLive_H1x"),
                row(1, "x", "Test_RcLive_H1x"), row(2, "o", "Test_RcLive_Outsider"), row(3, "n", "Nobody Known"),
                row(4, "h2", "Test_RcLive_H2")));

        // then
        assertThat(score(answer.widgets().get("live-score")))
                .as("a fuzzy name, a driver of neither team and an unknown name are never guessed; H2 keeps P4 without qualifying")
                .containsExactly("Test_RcLive_HOM=12", "Test_RcLive_AWY=0");
        assertThat(results.findAll()).as("a live call writes no result").noneMatch(r -> r.getRace().getId().equals(leg.getId()));
        assertThat(drivers.count()).as("a live call creates no driver").isEqualTo(driverCount);
    }

    @Test
    void givenRaceOutsideThePairing_whenScoringLive_thenUnknownReference() {
        // given
        var other = helper.createFullSeasonFixture("Test_RcLiveOther").race();
        var body = new LiveState(1, ref, other.getId().toString(), "race", List.of(row(1, "h1", "Test_RcLive_H1")), null);

        // when / then
        assertThatThrownBy(() -> live.live(body)).as("racecast must name a leg of the loaded pairing")
                .isInstanceOf(UnknownReferenceException.class);
    }

    @Test
    void givenInvalidVersionOrMode_whenScoringLive_thenRejectAsInvalid() {
        // when / then
        assertThatThrownBy(() -> live.live(new LiveState(2, ref, leg.getId().toString(), "race", List.of(), null)))
                .isInstanceOf(InvalidRacecastRequestException.class).hasMessage("v must be 1");
        assertThatThrownBy(() -> live.live(new LiveState(1, ref, leg.getId().toString(), "practice", List.of(), null)))
                .isInstanceOf(InvalidRacecastRequestException.class).hasMessage("mode must be race or qualifying");
        assertThatThrownBy(() -> live.live(new LiveState(1, ref, leg.getId().toString(), "race", null, null)))
                .isInstanceOf(InvalidRacecastRequestException.class).hasMessage("entries is required");
        var tooMany = java.util.stream.IntStream.rangeClosed(1, 65).mapToObj(pos -> row(pos, "e" + pos, "D" + pos)).toList();
        assertThatThrownBy(() -> live.live(new LiveState(1, ref, leg.getId().toString(), "race", tooMany, null)))
                .isInstanceOf(InvalidRacecastRequestException.class).hasMessage("entries must hold at most 64 rows");
        var longName = List.of(row(1, "e1", "x".repeat(129)));
        assertThatThrownBy(() -> live.live(new LiveState(1, ref, leg.getId().toString(), "race", longName, null)))
                .isInstanceOf(InvalidRacecastRequestException.class)
                .hasMessage("driver and entry must hold at most 128 characters");
    }

    @Test
    void givenPlayoffPairingWhoseTeam1IsTheLegsAwayTeam_whenScoringLive_thenTeam1ComesFirst() {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcLivePo");
        var playoff = helper.createPlayoffInPhase(fixture.season(), "Test_RcLivePo Cup", 2);
        var matchup = playoff.getRounds().getFirst().getMatchups().getFirst();
        matchup.setTeam1(fixture.awayTeam());
        matchup.setTeam2(fixture.homeTeam());
        var playoffLeg = new Race();
        playoffLeg.setMatchday(fixture.matchday());
        playoffLeg.setPlayoffMatchup(matchup);
        playoffLeg.setHomeTeamOverride(fixture.homeTeam());
        playoffLeg.setAwayTeamOverride(fixture.awayTeam());
        playoffLeg = races.save(playoffLeg);
        matchup.getRaces().add(playoffLeg);
        matchups.save(matchup);
        lineups.save(new RaceLineup(playoffLeg, helper.createDriver("Test_RcLivePo_H1", "H1"), fixture.homeTeam()));
        lineups.save(new RaceLineup(playoffLeg, helper.createDriver("Test_RcLivePo_A1", "A1"), fixture.awayTeam()));
        ref = RacecastReference.playoff(matchup.getId()).value();
        leg = playoffLeg;

        // when
        var answer = live.live(state("race", null, row(1, "h1", "Test_RcLivePo_H1"), row(2, "a1", "Test_RcLivePo_A1")));

        // then
        assertThat(score(answer.widgets().get("live-score")))
                .as("team1 first although it drives away in this leg: away 17 for P2, home 20 for P1")
                .containsExactly("Test_RcLivePo_AWY=17", "Test_RcLivePo_HOM=20");
    }

    @Test
    void givenPhaseWithoutRaceScoring_whenScoringLive_thenBothTeamsHaveZero() {
        // given
        leg.getMatchday().getPhase().setRaceScoring(null);
        entityManager.flush();

        // when
        var answer = live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // then
        assertThat(score(answer.widgets().get("live-score"))).as("without a race scoring nothing scores")
                .containsExactly("Test_RcLive_HOM=0", "Test_RcLive_AWY=0");
    }

    private LiveState state(String mode, LiveState.Lap fastest, LiveState.Row... rows) {
        return new LiveState(1, ref, leg.getId().toString(), mode, List.of(rows), fastest);
    }

    private static LiveState.Row row(int pos, String entry, String driver) {
        return new LiveState.Row(pos, entry, driver);
    }

    private static List<String> score(WidgetValue value) {
        return value.values().stream().map(v -> v.label() + "=" + v.value()).toList();
    }
}
