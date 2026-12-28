package org.ctc.sitegen.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * One occurrence of a calendar event. Timed occurrences carry {@code start} and {@code end}; all-day occurrences
 * carry {@code startDate} and an exclusive {@code endDate}. Text fields are {@code null} when absent or blank.
 */
public record CalendarOccurrence(String uid, Instant start, Instant end, LocalDate startDate, LocalDate endDate, boolean allDay,
                                 String title, String location, String description) {

    /** The instant used to order occurrences; all-day occurrences sort at the start of their day in UTC. */
    public Instant sortKey() {
        return allDay ? startDate.atStartOfDay(ZoneOffset.UTC).toInstant() : start;
    }

    /** The title, or a placeholder without one. */
    public String shownTitle() {
        return title == null || title.isBlank() ? "Untitled event" : title;
    }
}
