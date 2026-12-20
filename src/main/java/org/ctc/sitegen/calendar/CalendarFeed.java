package org.ctc.sitegen.calendar;

import java.util.List;

/**
 * The result of loading the feed: the parser's occurrences in start order, or a short public failure reason.
 * An available feed carries a {@code notice} when the expansion lost occurrences, otherwise {@code null}.
 */
public record CalendarFeed(List<CalendarOccurrence> occurrences, String failure, String notice) {

    public static CalendarFeed available(List<CalendarOccurrence> occurrences) {
        return available(occurrences, null);
    }

    public static CalendarFeed available(List<CalendarOccurrence> occurrences, String notice) {
        return new CalendarFeed(List.copyOf(occurrences), null, notice);
    }

    public static CalendarFeed unavailable(String reason) {
        return new CalendarFeed(List.of(), reason, null);
    }

    public boolean isAvailable() {
        return failure == null;
    }
}
