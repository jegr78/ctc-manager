package org.ctc.live;

import org.ctc.live.LivePositionResolver.LiveSource;
import org.ctc.live.LivePositionResolver.Placed;
import org.ctc.live.LivePositionResolver.Resolution;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LivePositionResolverTest {

    private final UUID a1 = UUID.randomUUID();
    private final UUID b1 = UUID.randomUUID();
    private final UUID b2 = UUID.randomUUID();
    private final UUID a2 = UUID.randomUUID();
    private final UUID b3 = UUID.randomUUID();
    private final UUID a3 = UUID.randomUUID();
    private final UUID a4 = UUID.randomUUID();
    private final List<UUID> drivers = List.of(a1, b1, b2, a2, b3, a3, a4);

    private Placed row(Resolution r, UUID id) {
        return r.rows().stream().filter(p -> p.driverId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void givenTelemetryGapsMatchingEntries_whenResolving_thenEnteredPositionsHold() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b2, 2, a2, 4, b3, 5, a4, 7);
        Map<UUID, Integer> manual = Map.of(b1, 3, a3, 6);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, drivers, telemetry, manual);

        // then
        assertThat(row(r, b1)).as("B1").isEqualTo(new Placed(b1, 3, 3, LiveSource.NO_SENDER));
        assertThat(row(r, a3)).as("A3").isEqualTo(new Placed(a3, 6, 6, LiveSource.NO_SENDER));
        assertThat(row(r, a1).source()).as("telemetry source").isEqualTo(LiveSource.TELEMETRY);
        assertThat(r.warnings()).as("warnings").isEmpty();
        assertThat(r.rows()).extracting(Placed::position).as("sorted").containsExactly(1, 2, 3, 4, 5, 6, 7);
    }

    @Test
    void givenTelemetryTakesEnteredPosition_whenResolving_thenNoSenderDriverMovesToNextGap() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b2, 2, a2, 3, b3, 5, a4, 7);
        Map<UUID, Integer> manual = Map.of(b1, 3, a3, 6);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, drivers, telemetry, manual);

        // then
        assertThat(row(r, b1)).as("B1").isEqualTo(new Placed(b1, 4, 3, LiveSource.NO_SENDER));
        assertThat(row(r, a3)).as("A3").isEqualTo(new Placed(a3, 6, 6, LiveSource.NO_SENDER));
    }

    @Test
    void givenNoTelemetryAndOneEnteredDriver_whenResolving_thenEnteredPositionHolds() {
        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, List.of(a1, b1, b2), Map.of(), Map.of(b1, 3));

        // then
        assertThat(row(r, b1)).as("a free entered position is kept, not compacted into the first gap")
                .isEqualTo(new Placed(b1, 3, 3, LiveSource.NO_SENDER));
        assertThat(row(r, a1).position()).as("A1 without entry").isNull();
        assertThat(row(r, b2).position()).as("B2 without entry").isNull();
    }

    @Test
    void givenCollidedDriverAndFreeEnteredDriver_whenResolving_thenFreeOneKeepsItsPosition() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b2, 2, a2, 3, b3, 5, a4, 7);
        Map<UUID, Integer> manual = Map.of(b1, 3, a3, 4);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, drivers, telemetry, manual);

        // then
        assertThat(row(r, a3)).as("A3's entered P4 is free and holds").isEqualTo(new Placed(a3, 4, 4, LiveSource.NO_SENDER));
        assertThat(row(r, b1)).as("B1's entered P3 is taken, so B1 takes the remaining gap")
                .isEqualTo(new Placed(b1, 6, 3, LiveSource.NO_SENDER));
    }

    @Test
    void givenOneDriverWithoutSenderAndNoEntry_whenResolving_thenDriverTakesTheOnlyGap() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b1, 2, b2, 3, a2, 4, b3, 5, a3, 7);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, drivers, telemetry, Map.of());

        // then
        assertThat(row(r, a4)).as("A4").isEqualTo(new Placed(a4, 6, null, LiveSource.NO_SENDER));
        assertThat(r.warnings()).as("warnings").isEmpty();
    }

    @Test
    void givenTwoUnenteredDriversWithoutSender_whenResolving_thenBothStayUnplaced() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b1, 2, b2, 3, a2, 4, b3, 5);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, drivers, telemetry, Map.of());

        // then
        assertThat(row(r, a3).position()).as("A3").isNull();
        assertThat(row(r, a4).position()).as("A4").isNull();
        assertThat(r.rows().subList(5, 7)).extracting(Placed::driverId).as("unplaced last in input order")
                .containsExactly(a3, a4);
    }

    @Test
    void givenManualMode_whenResolving_thenTelemetryIsIgnored() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b1, 2);
        Map<UUID, Integer> manual = new HashMap<>();
        manual.put(a1, 2);
        manual.put(b1, 1);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.MANUAL, List.of(a1, b1, b2), telemetry, manual);

        // then
        assertThat(r.rows()).as("rows").containsExactly(
                new Placed(b1, 1, 1, LiveSource.MANUAL),
                new Placed(a1, 2, 2, LiveSource.MANUAL),
                new Placed(b2, null, null, LiveSource.MANUAL));
        assertThat(r.warnings()).as("warnings").isEmpty();
    }

    @Test
    void givenGapCountDiffersFromMissingDrivers_whenResolving_thenWarningNamesBothCounts() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b1, 1, b2, 2);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, List.of(a1, b1, b2, a2), telemetry, Map.of());

        // then
        assertThat(r.warnings()).as("the duplicate leaves a second gap")
                .containsExactly("Telemetry position 1 is reported twice", "2 gaps for 1 drivers without sender");
    }

    @Test
    void givenTelemetryOutsideRange_whenResolving_thenWarnsAndTreatsDriverAsWithoutSender() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b1, 9);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, List.of(a1, b1), telemetry, Map.of(b1, 2));

        // then
        assertThat(r.warnings()).as("warnings").containsExactly("Telemetry position 9 is outside 1..2");
        assertThat(row(r, b1)).as("B1").isEqualTo(new Placed(b1, 2, 2, LiveSource.NO_SENDER));
    }

    @Test
    void givenNoTelemetryAndOneUnenteredDriver_whenResolving_thenDriverStaysUnplaced() {
        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, List.of(a1), Map.of(), Map.of());

        // then
        assertThat(row(r, a1)).as("without telemetry evidence the only gap is not filled")
                .isEqualTo(new Placed(a1, null, null, LiveSource.NO_SENDER));
    }

    @Test
    void givenTwoDriversOnSameTelemetryPosition_whenResolving_thenWarningNamesPosition() {
        // given
        Map<UUID, Integer> telemetry = Map.of(a1, 1, b1, 2, b2, 2);

        // when
        Resolution r = LivePositionResolver.resolve(LiveMode.TELEMETRY, List.of(a1, b1, b2), telemetry, Map.of());

        // then
        assertThat(r.warnings()).as("one warning per duplicated position").containsOnlyOnce("Telemetry position 2 is reported twice");
        assertThat(row(r, b1).position()).as("B1 keeps its position").isEqualTo(2);
        assertThat(row(r, b2).position()).as("B2 keeps its position").isEqualTo(2);
    }
}
