package org.ctc.domain.service;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Draws the logos of strangers anew, one at a time, because a small file can need much memory and time. */
@Component
public class SignupLogoConverter {

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RESULT_BYTES = 10 * 1024 * 1024;
    private static final int MAX_SIDE = 4096;
    private static final int MAX_RESULT_SIDE = 1024;

    private final PngConverter converter;
    private final Duration wait;
    private final Semaphore turn = new Semaphore(1);

    @Autowired
    public SignupLogoConverter(PngConverter converter) {
        this(converter, Duration.ofSeconds(10));
    }

    SignupLogoConverter(PngConverter converter, Duration wait) {
        this.converter = converter;
        this.wait = wait;
    }

    /**
     * Returns the logo as PNG with at most 1024 pixels per side.
     *
     * @throws SignupRejectedException when the logo is refused, or as BUSY when it cannot be converted at the moment
     */
    public byte[] convert(byte[] logo) {
        if (logo.length > MAX_BYTES) throw refused("The logo is larger than 2 MB.");
        if (!takeTurn()) throw busy();
        byte[] png;
        try {
            png = converter.reencode(logo, MAX_SIDE, MAX_RESULT_SIDE);
        } catch (ConversionUnavailableException unavailable) {
            throw busy();
        } catch (BusinessRuleException refused) {
            throw refused(refused.getMessage());
        } finally {
            turn.release();
        }
        if (png.length > MAX_RESULT_BYTES) {
            throw refused("The logo is larger than 10 MB after its conversion to PNG. Upload a smaller image.");
        }
        return png;
    }

    private boolean takeTurn() {
        try {
            return turn.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static SignupRejectedException refused(String message) {
        return new SignupRejectedException(Reason.INVALID, "logo", message);
    }

    private static SignupRejectedException busy() {
        return new SignupRejectedException(Reason.BUSY, null, "The logo cannot be processed at the moment. Please try again later.");
    }
}
