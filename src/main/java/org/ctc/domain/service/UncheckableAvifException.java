package org.ctc.domain.service;

/** An AVIF file is damaged or uses a feature {@link AvifGuard} does not read, so its real size stays unknown. */
public class UncheckableAvifException extends RuntimeException {

    private final boolean animatedOrLayered;

    public UncheckableAvifException(String message) {
        this(message, false);
    }

    UncheckableAvifException(String message, boolean animatedOrLayered) {
        super(message);
        this.animatedOrLayered = animatedOrLayered;
    }

    /** Whether the file is of a valid kind that is not read here, rather than damaged or unknown. */
    public boolean isAnimatedOrLayered() { return animatedOrLayered; }
}
