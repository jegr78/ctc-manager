package org.ctc.domain.picks;

import org.ctc.domain.exception.BusinessRuleException;

/** Refuses roster access with a message the bot may show to the member. */
public class RosterAccessException extends BusinessRuleException {
    public RosterAccessException(String message) {
        super(message);
    }
}
