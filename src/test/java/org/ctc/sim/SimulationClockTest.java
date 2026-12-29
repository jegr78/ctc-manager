package org.ctc.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class SimulationClockTest {

    private static final Instant REAL = Instant.parse("2027-04-01T12:00:00Z");

    private Instant real = REAL;
    private final SimulationClock clock = new SimulationClock(new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return real; }
    });

    @Test
    void givenNoCall_whenReading_thenItFollowsTheRealTime() {
        // when
        real = REAL.plusSeconds(5);

        // then
        assertThat(clock.instant()).isEqualTo(REAL.plusSeconds(5));
        assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    }

    @Test
    void givenFreshClock_whenSettingAPastInstant_thenItContinuesFromThere() {
        // given
        clock.set(Instant.parse("2020-01-01T00:00:00Z"));

        // when
        real = REAL.plusSeconds(5);

        // then
        assertThat(clock.instant()).isEqualTo(Instant.parse("2020-01-01T00:00:05Z"));
        assertThat(clock.withZone(ZoneId.of("Europe/Berlin")).instant()).isEqualTo(clock.instant());
    }

    @Test
    void givenSetClock_whenSettingAnEarlierInstant_thenItIsRefusedAndUnchanged() {
        // given
        var evening = Instant.parse("2027-03-20T21:00:00Z");
        clock.set(evening);

        // when / then
        assertThatThrownBy(() -> clock.set(evening.minusSeconds(1))).isInstanceOf(IllegalStateException.class);
        assertThat(clock.instant()).isEqualTo(evening);
        clock.set(evening.plus(Duration.ofDays(1)));
        assertThat(clock.instant()).isEqualTo(evening.plus(Duration.ofDays(1)));
    }
}
