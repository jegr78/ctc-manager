package org.ctc.sitegen.calendar;

import java.time.Instant;

/** A race's calendar event UID, its page below the site root and its start; {@code start} is null for a race without a start time. */
public record RaceLink(String uid, String href, Instant start) {
}
