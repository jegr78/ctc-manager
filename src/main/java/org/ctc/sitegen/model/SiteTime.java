package org.ctc.sitegen.model;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** An instant on a public page: its ISO form for scripts and its UTC text with and without the time of day. */
public record SiteTime(String iso, String text, String day) {

    private static final DateTimeFormatter TIMED = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm 'UTC'", Locale.ENGLISH);
    public static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

    /** Null without an instant. */
    public static SiteTime of(Instant instant) {
        if (instant == null) return null;
        var utc = instant.atZone(ZoneOffset.UTC);
        return new SiteTime(instant.toString(), TIMED.format(utc), DAY.format(utc));
    }
}
