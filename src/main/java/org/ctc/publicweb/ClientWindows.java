package org.ctc.publicweb;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;

/**
 * Counts per client within a fixed window that starts with the client's first entry. A full table drops the client
 * whose window started first, so a flood of addresses never locks others out.
 */
public final class ClientWindows {

    private static final int MAX_CLIENTS = 10_000;

    private final Clock clock;
    private final int limit;
    private final Duration length;
    private final int maxClients;
    /** Ordered by window start, oldest first: a new window goes to the end. */
    private final LinkedHashMap<String, Window> windows = new LinkedHashMap<>();

    private record Window(Instant start, int count) { }

    /**
     * @param admitted whether the client is within its limit; only then does the entry count
     * @param start the start of the client's window
     * @param remaining the time until the client gets a new window
     */
    public record Entry(boolean admitted, Instant start, Duration remaining) { }

    public ClientWindows(Clock clock, int limit, Duration length) {
        this(clock, limit, length, MAX_CLIENTS);
    }

    ClientWindows(Clock clock, int limit, Duration length, int maxClients) {
        this.clock = clock;
        this.limit = limit;
        this.length = length;
        this.maxClients = maxClients;
    }

    public synchronized Entry enter(String client) {
        var now = clock.instant();
        dropExpired(now);
        var current = windows.get(client);
        if (current == null) {
            while (windows.size() >= maxClients) windows.pollFirstEntry();
            current = new Window(now, 0);
        }
        boolean admitted = current.count() < limit;
        if (admitted) windows.put(client, new Window(current.start(), current.count() + 1));
        return new Entry(admitted, current.start(), Duration.between(now, current.start().plus(length)));
    }

    /** Takes back an admitted entry, unless its window has ended meanwhile. */
    public synchronized void giveBack(String client, Entry entry) {
        var current = windows.get(client);
        if (!entry.admitted() || current == null || !current.start().equals(entry.start())) return;
        if (current.count() == 1) windows.remove(client);
        else windows.put(client, new Window(current.start(), current.count() - 1));
    }

    synchronized int trackedClients() {
        return windows.size();
    }

    private void dropExpired(Instant now) {
        var oldest = windows.firstEntry();
        while (oldest != null && !now.isBefore(oldest.getValue().start().plus(length))) {
            windows.pollFirstEntry();
            oldest = windows.firstEntry();
        }
    }
}
