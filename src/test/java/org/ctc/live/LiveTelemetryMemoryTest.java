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
    void givenNewSnapshot_whenRemembering_thenReplacesPrevious() {
        // given
        memory.remember(race, Map.of(first, 1, second, 2), Set.of(), first);
        clock.advance(Duration.ofSeconds(2));

        // when
        memory.remember(race, Map.of(second, 1), Set.of(first), null);

        // then
        var snapshot = memory.snapshot(race).orElseThrow();
        assertThat(snapshot.positions()).as("the newer call replaces the positions").containsExactly(Map.entry(second, 1));
        assertThat(snapshot.withoutSender()).containsExactly(first);
        assertThat(snapshot.fastestDriver()).as("no fastest lap in the newer call").isNull();
        assertThat(snapshot.at()).isEqualTo(clock.instant());
        assertThat(memory.snapshot(UUID.randomUUID())).as("another race knows nothing").isEmpty();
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
