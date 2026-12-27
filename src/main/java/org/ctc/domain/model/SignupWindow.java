package org.ctc.domain.model;

import java.time.Instant;
import java.time.ZoneOffset;

/** Whether signups are switched on, and the optional instant from which they are closed again. */
public record SignupWindow(boolean open, Instant closesAt) {

    public static final int FIRST_YEAR = 2020;
    public static final int LAST_YEAR = 2099;

    public boolean plausible() {
        return closesAt == null || isPlausible(closesAt);
    }

    /** Whether a time of a signup or its season lies in the years the app works with. */
    public static boolean isPlausible(Instant time) {
        int year = time.atOffset(ZoneOffset.UTC).getYear();
        return year >= FIRST_YEAR && year <= LAST_YEAR;
    }

    public boolean accepts(Instant now) {
        return open && (closesAt == null || now.isBefore(closesAt));
    }
}
