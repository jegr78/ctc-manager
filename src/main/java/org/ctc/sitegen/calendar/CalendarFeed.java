package org.ctc.sitegen.calendar;

import java.util.List;

/** The result of loading the feed: the parser's occurrences in start order, or a short public failure reason. */
public record CalendarFeed(List<CalendarOccurrence> occurrences, String failure) {

    public static CalendarFeed available(List<CalendarOccurrence> occurrences) {
        return new CalendarFeed(List.copyOf(occurrences), null);
    }

    public static CalendarFeed unavailable(String reason) {
        return new CalendarFeed(List.of(), reason);
    }

    public boolean isAvailable() {
        return failure == null;
    }
}
