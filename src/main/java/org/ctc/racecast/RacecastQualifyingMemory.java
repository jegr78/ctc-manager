package org.ctc.racecast;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * The qualifying order of the latest qualifying-mode live call per reference and leg, by driver id.
 * CTC stores qualifying positions only with the results, so the live score takes them from here.
 * Kept in memory only: a live call writes nothing.
 */
@Component
public class RacecastQualifyingMemory {

    static final Duration RETENTION = Duration.ofHours(6);
    static final int CAPACITY = 256;

    private final Clock clock;
    private final Map<Key, Order> orders = new ConcurrentHashMap<>();

    public RacecastQualifyingMemory(Clock clock) {
        this.clock = clock;
    }

    private record Key(String reference, UUID leg) { }

    private record Order(Map<UUID, Integer> positions, Instant at) { }

    public void remember(String reference, UUID leg, Map<UUID, Integer> positionsByDriver) {
        var now = clock.instant();
        orders.values().removeIf(order -> order.at().isBefore(now.minus(RETENTION)));
        orders.put(new Key(reference, leg), new Order(Map.copyOf(positionsByDriver), now));
        while (orders.size() > CAPACITY) {
            orders.entrySet().stream().min(Comparator.comparing(entry -> entry.getValue().at()))
                    .ifPresent(oldest -> orders.remove(oldest.getKey()));
        }
    }

    /** Drops the leg's order under every reference. */
    public void forget(UUID leg) {
        orders.keySet().removeIf(key -> key.leg().equals(leg));
    }

    /** Qualifying positions by driver id, empty when none arrived within the retention. */
    public Map<UUID, Integer> positions(String reference, UUID leg) {
        var order = orders.get(new Key(reference, leg));
        if (order == null || order.at().isBefore(clock.instant().minus(RETENTION))) return Map.of();
        return order.positions();
    }
}
