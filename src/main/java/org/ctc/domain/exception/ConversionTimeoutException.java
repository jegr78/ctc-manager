package org.ctc.domain.exception;

/** The converter started but did not finish an image in time; the image or the converter can be the reason. */
public class ConversionTimeoutException extends BusinessRuleException {

    public ConversionTimeoutException(String message) {
        super(message);
    }
}
