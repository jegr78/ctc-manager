package org.ctc.sitegen.model;

import java.time.Instant;

/**
 * The first and last race start of a matchday. {@code last} is null for a single start; {@code sameDay} says that both
 * fall on one UTC day, which can still be two days in the visitor's timezone.
 */
public record MatchdaySpan(SiteTime first, SiteTime last, boolean sameDay) {

    public static MatchdaySpan of(Instant first, Instant last) {
        var start = SiteTime.of(first);
        var end = first.equals(last) ? null : SiteTime.of(last);
        return new MatchdaySpan(start, end, end != null && end.day().equals(start.day()));
    }
}
