package org.ctc.domain.exception;

/** Another matchday of the same phase or group already has this sort order. */
public class DuplicateSortOrderException extends BusinessRuleException {

    public DuplicateSortOrderException(String message) {
        super(message);
    }
}
