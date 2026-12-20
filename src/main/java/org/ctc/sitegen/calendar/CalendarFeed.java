package org.ctc.sitegen.calendar;

import java.time.Instant;
import java.util.List;

/**
 * The result of loading the feed: the parser's occurrences in start order, or a short public failure reason.
 * An available feed carries a {@code notice} when the expansion lost occurrences, otherwise {@code null};
 * {@code shownUntil} is then the instant from which occurrences may be missing.
 */
public record CalendarFeed(List<CalendarOccurrence> occurrences, String failure, String notice, Instant shownUntil) {

    public CalendarFeed {
        occurrences = List.copyOf(occurrences);
    }

    public static CalendarFeed available(List<CalendarOccurrence> occurrences) {
        return available(occurrences, null, null);
    }

    public static CalendarFeed available(List<CalendarOccurrence> occurrences, String notice, Instant shownUntil) {
        return new CalendarFeed(occurrences, null, notice, shownUntil);
    }

    public static CalendarFeed unavailable(String reason) {
        return new CalendarFeed(List.of(), reason, null, null);
    }

    public boolean isAvailable() {
        return failure == null;
    }
}
