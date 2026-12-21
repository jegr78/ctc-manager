package org.ctc.live;

import org.ctc.domain.exception.ValidationException;

/** The leg's live positions cannot be saved as sent: another save came first or the leg has results. */
public class LiveConflictException extends ValidationException {

    public LiveConflictException(String message) {
        super(message);
    }
}
