package org.ctc.domain.model;

import java.time.Instant;

/** Whether signups are switched on, and the optional instant from which they are closed again. */
public record SignupWindow(boolean open, Instant closesAt) {

    public boolean accepts(Instant now) {
        return open && (closesAt == null || now.isBefore(closesAt));
    }
}
