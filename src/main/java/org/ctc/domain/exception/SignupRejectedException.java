package org.ctc.domain.exception;

import lombok.Getter;

/** A refused team signup, with the reason and the form field it belongs to, or null when it concerns none. */
@Getter
public class SignupRejectedException extends BusinessRuleException {

    public enum Reason { INVALID, CLOSED, DUPLICATE, FULL, BUSY, OVERLOOKED_MATCH }

    private final Reason reason;
    private final String field;

    public SignupRejectedException(Reason reason, String field, String message) {
        super(message);
        this.reason = reason;
        this.field = field;
    }
}
