package org.ctc.live;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class LiveTelemetryFixtures {

    private LiveTelemetryFixtures() {
    }

    /** Remembers rows as if racecast had sent them at {@code at}. */
    public static void rememberAt(LiveTelemetryMemory memory, UUID raceId, Map<UUID, Integer> positions, Instant at) {
        memory.remember(raceId, positions, Set.of(), null, at);
    }
}
