package org.ctc.live;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** The latest racecast telemetry per leg and driver, kept in memory only. */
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

    /**
     * {@code positions} holds every driver's last known position, stale ones included; {@code staleDrivers} names
     * those whose last row is older than racecast's 30 s hold. {@code at} is the latest row's time and {@code stale}
     * is true once every known driver is stale.
     */
    public record Telemetry(Map<UUID, Integer> positions, Set<UUID> withoutSender, UUID fastestDriver, Instant at,
                            boolean stale, Set<UUID> staleDrivers) {
    }

    private record DriverRow(Integer position, Instant at) {
        boolean withoutSender() {
            return position == null;
        }
    }

    private record Snapshot(Map<UUID, DriverRow> drivers, UUID fastestDriver, Instant at) {
    }

    /** Merges a post; a null {@code fastestDriver} keeps the previous holder. */
    public void remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, UUID fastestDriver) {
        remember(raceId, gamePositions, withoutSender, fastestDriver != null, fastestDriver, clock.instant());
    }

    /** Merges a post; {@code fastestCarried} replaces the holder with {@code fastestDriver}, which may be null. */
    public void remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, boolean fastestCarried,
                         UUID fastestDriver) {
        remember(raceId, gamePositions, withoutSender, fastestCarried, fastestDriver, clock.instant());
    }

    void remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, UUID fastestDriver, Instant at) {
        remember(raceId, gamePositions, withoutSender, fastestDriver != null, fastestDriver, at);
    }

    private void remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, boolean fastestCarried,
                          UUID fastestDriver, Instant at) {
        if (gamePositions.isEmpty() && withoutSender.isEmpty() && !fastestCarried) return;
        var now = clock.instant();
        snapshots.values().removeIf(snapshot -> snapshot.at().isBefore(now.minus(RETENTION)));
        snapshots.compute(raceId, (id, previous) -> {
            var drivers = new HashMap<UUID, DriverRow>(previous == null ? Map.of() : previous.drivers());
            gamePositions.forEach((driver, position) -> drivers.put(driver, new DriverRow(position, at)));
            withoutSender.forEach(driver -> drivers.put(driver, new DriverRow(null, at)));
            var fastest = fastestCarried || previous == null ? fastestDriver : previous.fastestDriver();
            var latest = previous == null || at.isAfter(previous.at()) ? at : previous.at();
            return new Snapshot(Map.copyOf(drivers), fastest, latest);
        });
        while (snapshots.size() > CAPACITY) {
            snapshots.entrySet().stream().min(Comparator.comparing(entry -> entry.getValue().at()))
                    .ifPresent(oldest -> snapshots.remove(oldest.getKey()));
        }
    }

    public void forget(UUID raceId) {
        snapshots.remove(raceId);
    }

    public Optional<Telemetry> snapshot(UUID raceId) {
        var snapshot = snapshots.get(raceId);
        var now = clock.instant();
        if (snapshot == null || snapshot.at().isBefore(now.minus(RETENTION))) return Optional.empty();
        var staleBefore = now.minus(STALE_AFTER);
        var positions = snapshot.drivers().entrySet().stream().filter(entry -> !entry.getValue().withoutSender())
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> entry.getValue().position()));
        var withoutSender = snapshot.drivers().entrySet().stream().filter(entry -> entry.getValue().withoutSender())
                .map(Map.Entry::getKey).collect(Collectors.toUnmodifiableSet());
        var staleDrivers = snapshot.drivers().entrySet().stream()
                .filter(entry -> !entry.getValue().withoutSender() && entry.getValue().at().isBefore(staleBefore))
                .map(Map.Entry::getKey).collect(Collectors.toUnmodifiableSet());
        return Optional.of(new Telemetry(positions, withoutSender, snapshot.fastestDriver(), snapshot.at(),
                snapshot.at().isBefore(staleBefore), staleDrivers));
    }
}
