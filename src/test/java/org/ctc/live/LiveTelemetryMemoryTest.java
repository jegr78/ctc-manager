package org.ctc.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LiveTelemetryMemoryTest {

    private final MutableClock clock = new MutableClock();
    private final LiveTelemetryMemory memory = new LiveTelemetryMemory(clock);
    private final UUID race = UUID.randomUUID();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();

    @Test
    void givenTwoLegs_whenForgettingOne_thenOnlyItsSnapshotIsGone() {
        // given
        var other = UUID.randomUUID();
        memory.remember(race, Map.of(first, 1), Set.of(), first);
        memory.remember(other, Map.of(first, 2), Set.of(), null);

        // when
        memory.forget(race);

        // then
        assertThat(memory.snapshot(race)).as("the forgotten leg has no telemetry").isEmpty();
        assertThat(memory.snapshot(other)).as("another race keeps its telemetry").isPresent();
    }

    @Test
    void givenSnapshotOlderThan30Seconds_whenReading_thenMarkedStale() {
        // given
        memory.remember(race, Map.of(first, 1), Set.of(second), first);
        clock.advance(Duration.ofSeconds(30));
        var fresh = memory.snapshot(race).orElseThrow();

        // when
        clock.advance(Duration.ofSeconds(1));
        var stale = memory.snapshot(race).orElseThrow();

        // then
        assertThat(fresh.stale()).as("a snapshot of exactly 30 s is still fresh").isFalse();
        assertThat(stale.stale()).as("a snapshot older than 30 s is stale").isTrue();
        assertThat(stale.positions()).as("a stale snapshot keeps the last known positions").containsEntry(first, 1);
        assertThat(stale.withoutSender()).containsExactly(second);
        assertThat(stale.fastestDriver()).isEqualTo(first);
    }

    @Test
    void givenNewPost_whenRemembering_thenMergesPerDriver() {
        // given
        memory.remember(race, Map.of(first, 1, second, 2), Set.of(), first);
        clock.advance(Duration.ofSeconds(2));

        // when
        memory.remember(race, Map.of(second, 1), Set.of(first), null);

        // then
        var snapshot = memory.snapshot(race).orElseThrow();
        assertThat(snapshot.positions()).as("the newer row moves the second driver, the first lost his sender")
                .containsExactly(Map.entry(second, 1));
        assertThat(snapshot.withoutSender()).containsExactly(first);
        assertThat(snapshot.fastestDriver()).as("a post without fastest entry keeps the holder").isEqualTo(first);
        assertThat(snapshot.at()).isEqualTo(clock.instant());
        assertThat(memory.snapshot(UUID.randomUUID())).as("another race knows nothing").isEmpty();
    }

    @Test
    void givenTelemetry_whenEmptyRacePostArrives_thenPositionsKeptAndStaleAfter30Seconds() {
        // given
        memory.remember(race, Map.of(first, 1, second, 2), Set.of(), first);
        var rowTime = clock.instant();
        clock.advance(Duration.ofSeconds(20));

        // when
        memory.remember(race, Map.of(), Set.of(), false, null);
        clock.advance(Duration.ofSeconds(10));
        var fresh = memory.snapshot(race).orElseThrow();
        clock.advance(Duration.ofSeconds(1));
        var stale = memory.snapshot(race).orElseThrow();

        // then
        assertThat(fresh.at()).as("a keep-alive post does not move the row time").isEqualTo(rowTime);
        assertThat(fresh.staleDrivers()).as("30 s after the last row the drivers are still fresh").isEmpty();
        assertThat(stale.positions()).as("the empty post keeps every position")
                .containsExactlyInAnyOrderEntriesOf(Map.of(first, 1, second, 2));
        assertThat(stale.staleDrivers()).as("31 s after the last row both drivers are stale")
                .containsExactlyInAnyOrder(first, second);
        assertThat(stale.stale()).isTrue();
        assertThat(stale.fastestDriver()).isEqualTo(first);
    }

    @Test
    void givenTwoDrivers_whenPostCarriesOnlyOne_thenOtherKeepsPositionAndOwnTimestamp() {
        // given
        memory.remember(race, Map.of(first, 1, second, 2), Set.of(), null);
        clock.advance(Duration.ofSeconds(25));

        // when
        memory.remember(race, Map.of(first, 2), Set.of(), null);
        clock.advance(Duration.ofSeconds(6));

        // then
        var snapshot = memory.snapshot(race).orElseThrow();
        assertThat(snapshot.positions()).as("the second driver keeps P2 although the post left him out")
                .containsExactlyInAnyOrderEntriesOf(Map.of(first, 2, second, 2));
        assertThat(snapshot.staleDrivers()).as("only the driver without a recent row is stale").containsExactly(second);
        assertThat(snapshot.stale()).as("one fresh driver keeps the telemetry fresh").isFalse();
    }

    @Test
    void givenDriverRowWithDc_whenPosted_thenDriverWithoutSender() {
        // given
        memory.remember(race, Map.of(first, 1, second, 2), Set.of(), null);

        // when
        memory.remember(race, Map.of(), Set.of(second), null);

        // then
        var snapshot = memory.snapshot(race).orElseThrow();
        assertThat(snapshot.positions()).as("the disconnected driver loses his position").containsExactly(Map.entry(first, 1));
        assertThat(snapshot.withoutSender()).containsExactly(second);
    }

    @Test
    void givenFastestHolder_whenPostCarriesUnmatchedFastestEntry_thenHolderCleared() {
        // given
        memory.remember(race, Map.of(first, 1), Set.of(), first);

        // when
        memory.remember(race, Map.of(first, 1), Set.of(), true, null);

        // then
        assertThat(memory.snapshot(race).orElseThrow().fastestDriver())
                .as("a carried fastest entry replaces the holder even when it matches nobody").isNull();
    }

    @Test
    void givenSnapshotOlderThanTheRetention_whenReading_thenNothing() {
        // given
        memory.remember(race, Map.of(first, 1), Set.of(), null);

        // when
        clock.advance(LiveTelemetryMemory.RETENTION.plusSeconds(1));

        // then
        assertThat(memory.snapshot(race)).as("a snapshot past six hours is gone").isEmpty();
    }

    @Test
    void givenMoreSnapshotsThanTheCapacity_whenRemembering_thenTheOldestIsDropped() {
        // given
        memory.remember(race, Map.of(first, 1), Set.of(), null);

        // when
        for (int i = 0; i < LiveTelemetryMemory.CAPACITY; i++) {
            clock.advance(Duration.ofSeconds(1));
            memory.remember(UUID.randomUUID(), Map.of(first, 1), Set.of(), null);
        }

        // then
        assertThat(memory.snapshot(race)).as("the oldest of 257 snapshots makes room").isEmpty();
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2027-03-01T18:00:00Z");

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
