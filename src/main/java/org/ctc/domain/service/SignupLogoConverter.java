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

/**
 * Draws the logos of strangers anew, one at a time, because a small file can need much memory and time. Only a few
 * requests may wait for their turn, because each of them holds a thread and its logo.
 */
@Component
public class SignupLogoConverter {

    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SIDE = 4096;
    private static final int MAX_RESULT_SIDE = 1024;

    private static final int MAX_WAITING = 5;

    private final PngConverter converter;
    private final Duration wait;
    private final Semaphore turn = new Semaphore(1);
    private final Semaphore places = new Semaphore(1 + MAX_WAITING);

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
        if (logo.length > MAX_BYTES) throw tooLarge();
        if (!places.tryAcquire()) throw busy();
        try {
            return convertInTurn(logo);
        } finally {
            places.release();
        }
    }

    private byte[] convertInTurn(byte[] logo) {
        if (!takeTurn()) throw busy();
        try {
            return converter.reencode(logo, MAX_SIDE, MAX_RESULT_SIDE);
        } catch (ConversionUnavailableException unavailable) {
            throw busy();
        } catch (BusinessRuleException refused) {
            throw refused(refused.getMessage());
        } finally {
            turn.release();
        }
    }

    int freePlaces() {
        return places.availablePermits();
    }

    private boolean takeTurn() {
        try {
            return turn.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    static SignupRejectedException tooLarge() {
        return refused("The logo is larger than 2 MB.");
    }

    private static SignupRejectedException refused(String message) {
        return new SignupRejectedException(Reason.INVALID, "logo", message);
    }

    private static SignupRejectedException busy() {
        return new SignupRejectedException(Reason.BUSY, null, "The logo cannot be processed at the moment. Please try again later.");
    }
}
