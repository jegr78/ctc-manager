package org.ctc.domain.exception;

/** A phase whose groups share their matchdays already has one of this name. */
public class DuplicateMatchdayException extends BusinessRuleException {

    public DuplicateMatchdayException(String message) {
        super(message);
    }
}
