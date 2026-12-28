package org.ctc.domain.service;

/** An AVIF file is damaged or uses a feature {@link AvifGuard} does not read, so its real size stays unknown. */
public class UncheckableAvifException extends RuntimeException {

    public UncheckableAvifException(String message) {
        super(message);
    }
}
