package org.ctc.domain.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TieBreakRuleTest {

    private final Driver homeDriver = driver();
    private final Driver awayDriver = driver();
    private final Predicate<RaceResult> home = result -> result.getDriver() == homeDriver;

    @Test
    void givenFirstLegWithResults_whenDecide_thenWinnerOfFirstLegDecides() {
        // given
        var first = leg(Instant.parse("2026-10-24T20:00:00Z"), awayDriver, homeDriver);
        var second = leg(Instant.parse("2026-10-24T21:00:00Z"), homeDriver, awayDriver);
        // when
        var decision = TieBreakRule.decide(List.of(second, first), home);
        // then
        assertThat(decision).contains(new TieBreakRule.Decision(TieBreakRule.Side.AWAY, first));
    }

    @Test
    void givenFirstLegWithoutResults_whenDecide_thenNextLegWithResultsDecides() {
        // given
        var first = leg(Instant.parse("2026-10-24T20:00:00Z"));
        var second = leg(Instant.parse("2026-10-24T21:00:00Z"), homeDriver, awayDriver);
        // when
        var decision = TieBreakRule.decide(List.of(first, second), home);
        // then
        assertThat(decision).contains(new TieBreakRule.Decision(TieBreakRule.Side.HOME, second));
        assertThat(TieBreakRule.legNumber(List.of(first, second), second)).isEqualTo(2);
    }

    @Test
    void givenDisqualifiedP1_whenDecide_thenNextClassifiedDriverDecides() {
        // given
        var race = leg(Instant.parse("2026-10-24T20:00:00Z"), homeDriver, awayDriver);
        race.getResults().getFirst().setDisqualified(true);
        // when
        var decision = TieBreakRule.decide(List.of(race), home);
        // then
        assertThat(decision).map(TieBreakRule.Decision::side).contains(TieBreakRule.Side.AWAY);
    }

    @Test
    void givenLegWithoutDateTime_whenDecide_thenSortedLast() {
        // given
        var undated = leg(null, homeDriver, awayDriver);
        var dated = leg(Instant.parse("2026-10-24T21:00:00Z"), awayDriver, homeDriver);
        // when
        var decision = TieBreakRule.decide(List.of(undated, dated), home);
        // then
        assertThat(decision).map(TieBreakRule.Decision::race).contains(dated);
    }

    @Test
    void givenEqualDateTimes_whenDecide_thenRaceIdBreaksOrder() {
        // given
        var time = Instant.parse("2026-10-24T20:00:00Z");
        var low = leg(time, awayDriver, homeDriver);
        var high = leg(time, homeDriver, awayDriver);
        low.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        high.setId(UUID.fromString("00000000-0000-0000-0000-000000000002"));
        // when
        var decision = TieBreakRule.decide(List.of(high, low), home);
        // then
        assertThat(decision).map(TieBreakRule.Decision::race).contains(low);
    }

    @Test
    void givenUndatedPlayoffLegs_whenOrdering_thenTheMatchdayDecidesBeforeTheRaceId() {
        // given
        var second = onMatchday(leg(null), 102, "00000000-0000-0000-0000-000000000001");
        var first = onMatchday(leg(null), 101, "00000000-0000-0000-0000-000000000002");
        // when / then
        assertThat(TieBreakRule.ordered(List.of(second, first))).as("undated legs").containsExactly(first, second);
    }

    @Test
    void givenALaterMatchdayWithAnEarlierStart_whenOrdering_thenTheStartTimeDecides() {
        // given
        var late = onMatchday(leg(Instant.parse("2026-10-24T21:00:00Z")), 101, "00000000-0000-0000-0000-000000000001");
        var early = onMatchday(leg(Instant.parse("2026-10-24T20:00:00Z")), 102, "00000000-0000-0000-0000-000000000002");
        // when / then
        assertThat(TieBreakRule.ordered(List.of(late, early))).as("dated legs").containsExactly(early, late);
    }

    private static Race onMatchday(Race leg, int sortIndex, String id) {
        leg.setId(UUID.fromString(id));
        leg.setMatchday(new Matchday(new SeasonPhase(), "Test leg day " + sortIndex, sortIndex));
        return leg;
    }

    @Test
    void givenNoResults_whenDecide_thenEmpty() {
        // when
        var decision = TieBreakRule.decide(List.of(leg(Instant.parse("2026-10-24T20:00:00Z"))), home);
        // then
        assertThat(decision).isEmpty();
    }

    @Test
    void givenGuestOnHomeSide_whenDecide_thenPredicateAttributionWins() {
        // given
        var guest = driver();
        var race = leg(Instant.parse("2026-10-24T20:00:00Z"), guest, awayDriver);
        Predicate<RaceResult> attribution = result -> Set.of(homeDriver, guest).contains(result.getDriver());
        // when
        var decision = TieBreakRule.decide(List.of(race), attribution);
        // then
        assertThat(decision).map(TieBreakRule.Decision::side).contains(TieBreakRule.Side.HOME);
    }

    private static Driver driver() {
        var driver = new Driver();
        driver.setId(UUID.randomUUID());
        return driver;
    }

    @Test
    void givenDriversWhoDidNotStart_whenDecide_thenOnlyPlacedDriversCount() {
        // given
        var race = leg(Instant.parse("2026-10-24T20:00:00Z"), homeDriver, awayDriver);
        didNotStart(race.getResults().getFirst());
        var nobody = leg(Instant.parse("2026-10-24T20:00:00Z"), homeDriver);
        didNotStart(nobody.getResults().getFirst());
        // when / then
        assertThat(TieBreakRule.decide(List.of(race), home)).map(TieBreakRule.Decision::side).contains(TieBreakRule.Side.AWAY);
        assertThat(TieBreakRule.decide(List.of(nobody), home)).isEmpty();
    }

    @Test
    void givenDsqWithAndWithoutPoints_whenClassifying_thenOnlyTheLostPlaceMovesOthersUp() {
        // given
        var third = driver();
        var race = leg(Instant.parse("2026-10-24T20:00:00Z"), homeDriver, awayDriver, third);
        var results = race.getResults();
        results.get(0).setDisqualified(true);
        results.get(0).setDsqKeepsPoints(true);
        results.get(1).setDisqualified(true);
        // when / then
        assertThat(results).extracting(RaceResult::getClassificationPosition).containsExactly(1, 0, 2);
        assertThat(TieBreakRule.decide(List.of(race), result -> result.getDriver() == third)).map(TieBreakRule.Decision::side)
                .as("a disqualified driver never wins the tie-break").contains(TieBreakRule.Side.HOME);
    }

    private static void didNotStart(RaceResult result) {
        result.setOutcome(RaceOutcome.DNS);
        result.setPosition(0);
        result.setQualiPosition(0);
    }

    private static Race leg(Instant start, Driver... finishingOrder) {
        var race = new Race();
        race.setId(UUID.randomUUID());
        race.setDateTime(start);
        var results = new ArrayList<RaceResult>();
        for (int i = 0; i < finishingOrder.length; i++) {
            results.add(new RaceResult(race, finishingOrder[i], i + 1, i + 1, false));
        }
        race.setResults(results);
        return race;
    }
}
