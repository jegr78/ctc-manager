package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.ctc.TestHelper;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LiveMode;
import org.ctc.live.LiveTelemetryFixtures;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.WidgetValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    @Autowired LiveEntryService liveEntries;
    @Autowired LiveTelemetryMemory telemetry;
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
        assertThat(answer.widgets().get("live-score").provisional()).as("an unsaved leg is provisional").isTrue();
    }

    @Test
    void givenSecondLegWithSwappedHomeAndStoredFirstLeg_whenScoringLive_thenAlternateLegAndTotalInMatchOrder() {
        // given
        var home = leg.getMatch().getHomeTeam();
        var away = leg.getMatch().getAwayTeam();
        leg.setDateTime(Instant.parse("2026-12-01T20:00:00Z"));
        var second = helper.createRace(leg.getMatchday(), leg.getMatch());
        second.setHomeTeamOverride(away);
        second.setAwayTeamOverride(home);
        second.setDateTime(Instant.parse("2026-12-08T20:00:00Z"));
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
        var legView = live.live(body, Instant.ofEpochSecond(0));
        var totalView = live.live(body, Instant.ofEpochSecond(8));

        // then
        assertThat(score(legView.widgets().get("live-score")))
                .as("leg 2 live: A1 wins 20, H1 second 17, still in the match's home/away order")
                .containsExactly("Test_RcLive_HOM · Race 2=17", "Test_RcLive_AWY · Race 2=20");
        assertThat(score(totalView.widgets().get("live-score")))
                .as("leg 1 stored 25 (20+3+2) to 19 (17+2), plus leg 2 live")
                .containsExactly("Test_RcLive_HOM · Total=42", "Test_RcLive_AWY · Total=39");
        assertThat(totalView.widgets().get("live-score").provisional())
                .as("the total stays provisional while leg 2 is unsaved").isTrue();
    }

    @Test
    void givenRowsWithGamePositions_whenScoringLive_thenGamePositionsCountNotRacecastOrder() {
        // when
        var answer = live.live(state("race", null, gameRow(1, 2, "h1", "Test_RcLive_H1", "racing"),
                gameRow(2, 1, "a1", "Test_RcLive_A1", "racing")));

        // then
        assertThat(score(answer.widgets().get("live-score")))
                .as("A1 is first in the game although racecast lists H1 first: away 20, home 17")
                .containsExactly("Test_RcLive_HOM=17", "Test_RcLive_AWY=20");
    }

    @Test
    void givenOldRacecastWithoutGamePos_whenScoringLive_thenPosCountsAsBefore() {
        // when
        var answer = live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // then
        assertThat(score(answer.widgets().get("live-score")))
                .as("without game_pos racecast's pos counts: home 20 for P1, away 17 for P2")
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=17");
    }

    @Test
    void givenNoSenderRowAndManualEntry_whenScoringLive_thenManualPositionScores() {
        // given
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        liveEntries.save(leg.getId(), 0, LiveMode.TELEMETRY, List.of(new LiveEntryRow(a1.getId(), 3, null, false)));

        // when
        var answer = live.live(state("race", null, gameRow(1, 1, "h1", "Test_RcLive_H1", "racing"),
                gameRow(2, 2, "a1", "Test_RcLive_A1", "no_sender"), gameRow(3, 3, "a2", "Test_RcLive_A2", "dc")));

        // then
        assertThat(score(answer.widgets().get("live-score")))
                .as("H1 20 from telemetry; A1 without sender scores its entered P3 (14); A2 disconnected scores nothing")
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=14");
    }

    @Test
    void givenTelemetry_whenEmptyRacePostArrives_thenPositionsKeptAndStaleAfter30Seconds() {
        // given
        live.live(state("race", new LiveState.Lap("h1", "Test_RcLive_H1"),
                row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));
        var before = telemetry.snapshot(leg.getId()).orElseThrow();

        // when
        var answer = live.live(state("race", null));
        live.live(state("race", null, row(1, "x", "Nobody Known")));

        // then
        var after = telemetry.snapshot(leg.getId()).orElseThrow();
        assertThat(after.positions()).as("empty and unmatched posts keep every position").isEqualTo(before.positions());
        assertThat(after.at()).as("a keep-alive does not refresh the row time, so staleness runs from the last row")
                .isEqualTo(before.at());
        assertThat(after.fastestDriver()).as("a post without fastest entry keeps the holder")
                .isEqualTo(before.fastestDriver()).isNotNull();
        assertThat(score(answer.widgets().get("live-score"))).as("the score keeps H1 20+2 and A1 17")
                .containsExactly("Test_RcLive_HOM=22", "Test_RcLive_AWY=17");
    }

    @Test
    void givenTwoDrivers_whenPostCarriesOnlyOne_thenOtherKeepsPositionAndOwnTimestamp() {
        // given
        var h1 = drivers.findByPsnId("Test_RcLive_H1").orElseThrow();
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        var answer = live.live(state("race", null, gameRow(1, 3, "h1", "Test_RcLive_H1", "racing")));

        // then
        var snapshot = telemetry.snapshot(leg.getId()).orElseThrow();
        assertThat(snapshot.positions()).as("A1 keeps P2 from the earlier post")
                .containsEntry(h1.getId(), 3).containsEntry(a1.getId(), 2);
        assertThat(snapshot.staleDrivers()).as("both rows are recent").isEmpty();
        assertThat(score(answer.widgets().get("live-score"))).as("H1 P3 scores 14, A1 still P2 scores 17")
                .containsExactly("Test_RcLive_HOM=14", "Test_RcLive_AWY=17");
    }

    @Test
    void givenDriverRowWithDc_whenPosted_thenDriverWithoutSender() {
        // given
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        var answer = live.live(state("race", null, gameRow(2, 2, "a1", "Test_RcLive_A1", "dc")));

        // then
        var snapshot = telemetry.snapshot(leg.getId()).orElseThrow();
        assertThat(snapshot.positions()).as("the disconnected driver loses his telemetry position")
                .doesNotContainKey(a1.getId());
        assertThat(snapshot.withoutSender()).containsExactly(a1.getId());
        assertThat(score(answer.widgets().get("live-score")))
                .as("H1 keeps P1 (20); A1 without sender and entry scores nothing")
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"no_data", "est", "retired"})
    void givenQuietRowWithoutGamePosition_whenPosted_thenDriverWithoutSender(String status) {
        // given
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        live.live(state("race", null, new LiveState.Row(2, "a1", "Test_RcLive_A1", null, status)));

        // then
        var snapshot = telemetry.snapshot(leg.getId()).orElseThrow();
        assertThat(snapshot.positions()).as("racecast's estimated pos of a quiet %s row is not a game position", status)
                .doesNotContainKey(a1.getId());
        assertThat(snapshot.withoutSender()).containsExactly(a1.getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"no_sender", "dc", "no_data", "est", "retired"})
    void givenQuietRow_whenScoringLive_thenDriverScoresOnlyThroughAdminEntry(String status) {
        // given
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        var quiet = live.live(state("race", null, new LiveState.Row(2, "a1", "Test_RcLive_A1", null, status)));
        liveEntries.save(leg.getId(), 0, LiveMode.TELEMETRY, List.of(new LiveEntryRow(a1.getId(), 3, null, false)));
        var entered = live.live(state("race", null));

        // then
        assertThat(score(quiet.widgets().get("live-score")))
                .as("a %s row takes A1's P2 (17) away at once; without an entry he scores nothing", status)
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=0");
        assertThat(score(entered.widgets().get("live-score")))
                .as("the admin's P3 entry places A1 without sender (14)")
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=14");
    }

    @Test
    void givenQuietRowThatCarriesGamePosition_whenPosted_thenQuietStatusWinsAndDriverHasNoSender() {
        // given
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        var answer = live.live(state("race", null, gameRow(3, 3, "a1", "Test_RcLive_A1", "est")));

        // then
        var snapshot = telemetry.snapshot(leg.getId()).orElseThrow();
        assertThat(snapshot.positions()).as("an est row's game_pos is not trusted").doesNotContainKey(a1.getId());
        assertThat(snapshot.withoutSender()).containsExactly(a1.getId());
        assertThat(score(answer.widgets().get("live-score"))).as("A1 without sender and entry scores nothing")
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=0");
    }

    @Test
    void givenOldTelemetry_whenRedFlagRowWithoutGamePosition_thenDriverKeepsPositionAndRowTime() {
        // given
        var h1 = drivers.findByPsnId("Test_RcLive_H1").orElseThrow();
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        LiveTelemetryFixtures.rememberAt(telemetry, leg.getId(), Map.of(a1.getId(), 2), Instant.now().minusSeconds(60));
        live.live(state("race", null, gameRow(1, 1, "h1", "Test_RcLive_H1", "racing")));

        // when
        var answer = live.live(state("race", new LiveState.Lap("a1", "Test_RcLive_A1"),
                new LiveState.Row(5, "a1", "Test_RcLive_A1", null, "red_flag")));

        // then
        var snapshot = telemetry.snapshot(leg.getId()).orElseThrow();
        assertThat(snapshot.positions()).as("a red flag row without game_pos keeps A1's last game position, not pos 5")
                .containsEntry(a1.getId(), 2).containsEntry(h1.getId(), 1);
        assertThat(snapshot.staleDrivers()).as("the red flag row does not refresh A1's row time")
                .containsExactly(a1.getId());
        assertThat(snapshot.withoutSender()).as("a red flag row is not a driver without sender").isEmpty();
        assertThat(snapshot.fastestDriver()).as("the fastest entry of a red flag row still names its driver")
                .isEqualTo(a1.getId());
        assertThat(score(answer.widgets().get("live-score"))).as("H1 20, A1 keeps P2 17 and the fastest lap 2")
                .containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=19");
    }

    @Test
    void givenRedFlagRowWithGamePosition_whenPosted_thenGamePositionPlacesTheDriver() {
        // given
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        live.live(state("race", null, gameRow(5, 3, "a1", "Test_RcLive_A1", "red_flag")));

        // then
        assertThat(telemetry.snapshot(leg.getId()).orElseThrow().positions())
                .as("a red flag row with game_pos counts like any other").containsEntry(a1.getId(), 3);
    }

    @Test
    void givenOldRacecastWithoutGamePos_whenRedFlagRowsArrive_thenPositionsFreeze() {
        // given
        var h1 = drivers.findByPsnId("Test_RcLive_H1").orElseThrow();
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        live.live(state("race", null, row(1, "h1", "Test_RcLive_H1"), row(2, "a1", "Test_RcLive_A1")));

        // when
        var answer = live.live(state("race", null, new LiveState.Row(1, "a1", "Test_RcLive_A1", null, "red_flag"),
                new LiveState.Row(2, "h1", "Test_RcLive_H1", null, "red_flag")));

        // then
        assertThat(telemetry.snapshot(leg.getId()).orElseThrow().positions())
                .as("an older racecast's estimated order under red flag changes no position")
                .containsEntry(h1.getId(), 1).containsEntry(a1.getId(), 2);
        assertThat(score(answer.widgets().get("live-score"))).containsExactly("Test_RcLive_HOM=20", "Test_RcLive_AWY=17");
    }

    @Test
    void givenUnsavedLeg_whenScoringLive_thenValueIsProvisional() {
        // when
        var answer = live.live(state("race", null, row(1, "h1", "Test_RcLive_H1")));

        // then
        assertThat(answer.widgets().get("live-score").provisional()).as("an unsaved leg may still change").isTrue();
    }

    @Test
    void givenSavedLeg_whenScoringLive_thenStoredScoreWithoutProvisionalMarker() {
        // given
        var h1 = drivers.findByPsnId("Test_RcLive_H1").orElseThrow();
        var a1 = drivers.findByPsnId("Test_RcLive_A1").orElseThrow();
        raceService.saveResults(leg.getId(), List.of(
                new RaceService.RaceResultData(h1.getId(), h1.getPsnId(), null, 1, 1, false),
                new RaceService.RaceResultData(a1.getId(), a1.getPsnId(), null, 2, 2, false)));
        entityManager.flush();
        entityManager.clear();

        // when
        var answer = live.live(state("race", null, row(1, "a1", "Test_RcLive_A1"), row(2, "h1", "Test_RcLive_H1")));

        // then
        assertThat(score(answer.widgets().get("live-score")))
                .as("a saved leg answers its stored points (20+3, 17+2), not the telemetry")
                .containsExactly("Test_RcLive_HOM=23", "Test_RcLive_AWY=19");
        assertThat(answer.widgets().get("live-score").provisional()).as("a saved leg is final").isNull();
        assertThat(telemetry.snapshot(leg.getId())).as("a saved leg keeps no telemetry").isEmpty();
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
    void givenQualifyingOrder_whenLaterPostMatchesNobody_thenOrderKept() {
        // given
        live.live(state("qualifying", null, row(1, "a1", "Test_RcLive_A1"), row(2, "h1", "Test_RcLive_H1"),
                row(3, "h2", "Test_RcLive_H2"), row(4, "a2", "Test_RcLive_A2")));

        // when
        var afterEmpty = live.live(state("qualifying", null));
        var afterUnmatched = live.live(state("qualifying", null, row(1, "x", "Test_RcLive_Unknown")));

        // then
        assertThat(score(afterEmpty.widgets().get("live-score"))).as("an empty post keeps the qualifying order")
                .containsExactly("Test_RcLive_HOM=3", "Test_RcLive_AWY=3");
        assertThat(score(afterUnmatched.widgets().get("live-score"))).as("so does a post without a known driver")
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
    void givenPlayoffPairingWhoseTeam2IsAtHomeInRace1_whenScoringLive_thenTeam2ComesFirst() {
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
                .as("the home team of race 1 first although it holds the second slot: 20 for P1, 17 for P2")
                .containsExactly("Test_RcLivePo_HOM=20", "Test_RcLivePo_AWY=17");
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
        return new LiveState.Row(pos, entry, driver, null, null);
    }

    private static LiveState.Row gameRow(int pos, int gamePos, String entry, String driver, String status) {
        return new LiveState.Row(pos, entry, driver, gamePos, status);
    }

    private static List<String> score(WidgetValue value) {
        return value.values().stream().map(v -> v.label() + "=" + v.value()).toList();
    }
}
