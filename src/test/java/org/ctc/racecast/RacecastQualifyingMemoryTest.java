package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RacecastQualifyingMemoryTest {

    private final MutableClock clock = new MutableClock();
    private final RacecastQualifyingMemory memory = new RacecastQualifyingMemory(clock);
    private final UUID driver = UUID.randomUUID();

    @Test
    void givenTwoLegsOfOneReference_whenRemembering_thenEachLegKeepsItsOwnOrder() {
        // given
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();

        // when
        memory.remember("match-a", first, Map.of(driver, 1));
        memory.remember("match-a", second, Map.of(driver, 2));

        // then
        assertThat(memory.positions("match-a", first)).as("leg 1's order").containsEntry(driver, 1);
        assertThat(memory.positions("match-a", second)).as("leg 2's order").containsEntry(driver, 2);
        assertThat(memory.positions("match-b", first)).as("another reference knows nothing").isEmpty();
    }

    @Test
    void givenLegOrderUnderTwoReferences_whenForgettingTheLeg_thenBothOrdersGoneAndOtherLegsKept() {
        // given
        var leg = UUID.randomUUID();
        var other = UUID.randomUUID();
        memory.remember("match-a", leg, Map.of(driver, 1));
        memory.remember("playoff-b", leg, Map.of(driver, 2));
        memory.remember("match-a", other, Map.of(driver, 3));

        // when
        memory.forget(leg);

        // then
        assertThat(memory.positions("match-a", leg)).as("the leg's order under the match is gone").isEmpty();
        assertThat(memory.positions("playoff-b", leg)).as("and under the playoff").isEmpty();
        assertThat(memory.positions("match-a", other)).as("another leg keeps its order").containsEntry(driver, 3);
    }

    @Test
    void givenOrderOlderThanTheRetention_whenAsking_thenNoOrder() {
        // given
        var leg = UUID.randomUUID();
        memory.remember("match-a", leg, Map.of(driver, 1));

        // when
        clock.advance(RacecastQualifyingMemory.RETENTION.plusSeconds(1));

        // then
        assertThat(memory.positions("match-a", leg)).as("an order past six hours is gone").isEmpty();
    }

    @Test
    void givenMoreOrdersThanTheCapacity_whenRemembering_thenTheOldestIsDropped() {
        // given
        var oldest = UUID.randomUUID();
        memory.remember("match-a", oldest, Map.of(driver, 1));

        // when
        for (int i = 0; i < RacecastQualifyingMemory.CAPACITY; i++) {
            clock.advance(Duration.ofSeconds(1));
            memory.remember("match-a", UUID.randomUUID(), Map.of(driver, 1));
        }

        // then
        assertThat(memory.positions("match-a", oldest)).as("the oldest of 257 orders makes room").isEmpty();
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
