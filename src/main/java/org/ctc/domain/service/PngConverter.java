package org.ctc.domain.service;

import org.ctc.domain.exception.BusinessRuleException;

/** Turns images that {@code ImageIO} cannot read into PNG. */
public interface PngConverter {

    /**
     * Converts WebP and AVIF and keeps their transparency; returns PNG, JPEG and GIF unchanged.
     *
     * @throws BusinessRuleException when the image is unreadable, animated or too large
     */
    byte[] toPng(byte[] image);
}
