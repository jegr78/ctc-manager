package org.ctc.domain.exception;

/** A passing condition stopped the request before it changed anything; the message may be shown and the same step repeated. */
public class RetryLaterException extends BusinessRuleException {
    public RetryLaterException(String message) {
        super(message);
    }
}
