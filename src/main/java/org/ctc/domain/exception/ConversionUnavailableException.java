package org.ctc.domain.exception;

/** An image was not converted because the converter itself could not start or crashed, so the image is not to blame. */
public class ConversionUnavailableException extends BusinessRuleException {

    public ConversionUnavailableException(String message) {
        super(message);
    }
}
