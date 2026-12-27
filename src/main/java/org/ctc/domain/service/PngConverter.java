package org.ctc.domain.service;

import org.ctc.domain.exception.BusinessRuleException;

/** Turns images into PNG without {@code ImageIO}. */
public interface PngConverter {

    /**
     * Converts WebP and AVIF and keeps their transparency; returns PNG, JPEG and GIF unchanged.
     *
     * @throws BusinessRuleException when the image is unreadable, animated or too large
     */
    byte[] toPng(byte[] image);

    /**
     * Draws a PNG, JPEG, WebP or AVIF image anew and returns it as PNG, so that nothing else of the file remains.
     *
     * @param maxSide the largest width and height in pixels
     * @throws BusinessRuleException when the image has another format or is unreadable, animated or too large
     */
    byte[] reencode(byte[] image, int maxSide);
}
