package org.ctc.sitegen.calendar;

import java.time.Instant;

/** A race's calendar event UID, its page below the site root and its start. */
public record RaceLink(String uid, String href, Instant start) {
}
