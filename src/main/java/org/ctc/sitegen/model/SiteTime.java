package org.ctc.sitegen.model;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** An instant on a public page: its ISO form for scripts and its UTC text with and without the time of day. */
public record SiteTime(String iso, String text, String day) {

    private static final DateTimeFormatter TIMED = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm 'UTC'", Locale.ENGLISH);
    public static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

    public static final DateTimeFormatter SHORT_MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH);
    private static final DateTimeFormatter LONG_DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter RANGE_DAY = DateTimeFormatter.ofPattern("EEE d MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    /** Null without an instant. */
    public static SiteTime of(Instant instant) {
        if (instant == null) return null;
        var utc = instant.atZone(ZoneOffset.UTC);
        return new SiteTime(instant.toString(), TIMED.format(utc), DAY.format(utc));
    }

    /** "Sunday, 31 January 2027, 23:00 UTC", with the end as well when it is on another day. */
    public static String longText(Instant start, Instant end) {
        var from = start.atZone(ZoneOffset.UTC);
        var to = end.atZone(ZoneOffset.UTC);
        if (!to.minusNanos(1).toLocalDate().isAfter(from.toLocalDate())) return LONG_DAY.format(from) + ", " + TIME.format(from) + " UTC";
        return RANGE_DAY.format(from) + ", " + TIME.format(from) + " – " + RANGE_DAY.format(to) + ", " + TIME.format(to) + " UTC";
    }

    /** "Friday, 19 March 2027" or "Fri 19 – Sun 21 March 2027"; {@code last} is inclusive. */
    public static String longText(LocalDate first, LocalDate last) {
        if (!last.isAfter(first)) return LONG_DAY.format(first);
        String shared = first.getYear() != last.getYear() ? " MMMM yyyy" : first.getMonth() != last.getMonth() ? " MMMM" : "";
        return DateTimeFormatter.ofPattern("EEE d" + shared, Locale.ENGLISH).format(first) + " – " + RANGE_DAY.format(last);
    }
}
