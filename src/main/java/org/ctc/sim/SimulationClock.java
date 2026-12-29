package org.ctc.sim;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** The clock of the simulation. It follows the real time until it is set, and runs on from there. */
@Component
@Primary
@Profile("sim")
public class SimulationClock extends Clock {

    private final Clock real;
    private Duration offset;

    @Autowired
    public SimulationClock() {
        this(Clock.systemUTC());
    }

    SimulationClock(Clock real) {
        this.real = real;
    }

    /**
     * Sets the time. The first call may choose any time, every later one only a later time.
     *
     * @throws IllegalStateException when a set clock would go back; it keeps its time then
     */
    public synchronized void set(Instant target) {
        if (offset != null && target.isBefore(instant())) {
            throw new IllegalStateException("The clock of the simulation never goes back");
        }
        offset = Duration.between(real.instant(), target);
    }

    @Override
    public synchronized Instant instant() {
        return offset == null ? real.instant() : real.instant().plus(offset);
    }

    @Override
    public ZoneId getZone() {
        return real.getZone();
    }

    @Override
    public Clock withZone(ZoneId zone) {
        var source = this;
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return zone;
            }

            @Override
            public Clock withZone(ZoneId other) {
                return source.withZone(other);
            }

            @Override
            public Instant instant() {
                return source.instant();
            }
        };
    }
}
