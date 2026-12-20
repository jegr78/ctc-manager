package org.ctc.live;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** The latest racecast telemetry per leg, kept in memory only. */
@Component
public class LiveTelemetryMemory {

    static final Duration RETENTION = Duration.ofHours(6);
    static final Duration STALE_AFTER = Duration.ofSeconds(30);
    static final int CAPACITY = 256;

    private final Clock clock;
    private final Map<UUID, Snapshot> snapshots = new ConcurrentHashMap<>();

    public LiveTelemetryMemory(Clock clock) {
        this.clock = clock;
    }

    /** {@code stale} once the snapshot is older than racecast's 30 s hold; its positions still count. */
    public record Telemetry(Map<UUID, Integer> positions, Set<UUID> withoutSender, UUID fastestDriver, Instant at,
                            boolean stale) {
    }

    private record Snapshot(Map<UUID, Integer> positions, Set<UUID> withoutSender, UUID fastestDriver, Instant at) {
    }

    public void remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, UUID fastestDriver) {
        remember(raceId, gamePositions, withoutSender, fastestDriver, clock.instant());
    }

    void remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, UUID fastestDriver, Instant at) {
        var now = clock.instant();
        snapshots.values().removeIf(snapshot -> snapshot.at().isBefore(now.minus(RETENTION)));
        snapshots.put(raceId, new Snapshot(Map.copyOf(gamePositions), Set.copyOf(withoutSender), fastestDriver, at));
        while (snapshots.size() > CAPACITY) {
            snapshots.entrySet().stream().min(Comparator.comparing(entry -> entry.getValue().at()))
                    .ifPresent(oldest -> snapshots.remove(oldest.getKey()));
        }
    }

    public Optional<Telemetry> snapshot(UUID raceId) {
        var snapshot = snapshots.get(raceId);
        var now = clock.instant();
        if (snapshot == null || snapshot.at().isBefore(now.minus(RETENTION))) return Optional.empty();
        return Optional.of(new Telemetry(snapshot.positions(), snapshot.withoutSender(), snapshot.fastestDriver(),
                snapshot.at(), snapshot.at().isBefore(now.minus(STALE_AFTER))));
    }
}
