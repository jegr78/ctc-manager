package org.ctc.domain.service;

import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;

/** Turns images into PNG without {@code ImageIO}. */
public interface PngConverter {

    /**
     * Converts WebP and AVIF and keeps their transparency; returns PNG, JPEG and GIF unchanged.
     *
     * @throws BusinessRuleException when the image is unreadable, animated or too large
     */
    byte[] toPng(byte[] image);

    /**
     * Draws a PNG, JPEG, WebP or AVIF image from an untrusted sender anew and returns it as PNG, so that nothing else
     * of the file remains. AVIF files must hold still pictures whose real size {@link AvifGuard} can read.
     *
     * @param maxSide the largest width and height in pixels the image may have
     * @param maxResultSide the largest width and height of the PNG; larger images shrink in proportion
     * @throws ConversionUnavailableException when the converter cannot start or crashes
     * @throws ConversionTimeoutException when the conversion takes too long
     * @throws BusinessRuleException when the image has another format or is unreadable, animated or too large
     */
    byte[] reencode(byte[] image, int maxSide, int maxResultSide);
}
