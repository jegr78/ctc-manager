package org.ctc.sitegen.calendar;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/** The time range of occurrences to expand. */
public record CalendarWindow(Instant from, Instant to) {

    /** From the first day of the previous month (UTC) up to twelve months after {@code now}. */
    public static CalendarWindow around(Instant now) {
        ZonedDateTime utcNow = now.atZone(ZoneOffset.UTC);
        Instant from = utcNow.toLocalDate().withDayOfMonth(1).minusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return new CalendarWindow(from, utcNow.plusMonths(12).toInstant());
    }
}
