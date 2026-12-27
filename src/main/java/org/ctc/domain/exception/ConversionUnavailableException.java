package org.ctc.domain.exception;

/** An image was not converted because the converter itself could not start, whatever the image holds. */
public class ConversionUnavailableException extends BusinessRuleException {

    public ConversionUnavailableException(String message) {
        super(message);
    }
}
