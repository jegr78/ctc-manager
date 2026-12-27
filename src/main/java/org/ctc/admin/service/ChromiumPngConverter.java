package org.ctc.admin.service;

import com.microsoft.playwright.PlaywrightException;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.PngConverter;
import org.springframework.stereotype.Component;

/** Converts WebP and AVIF through the bundled Chromium, which decodes both with transparency. */
@Slf4j
@Component
public class ChromiumPngConverter implements PngConverter {

	private static final long MAX_PIXELS = 40_000_000;

	@Override
	public byte[] toPng(byte[] image) {
		if (ImageContent.isGif(image)) return image;
		var format = ImageContent.detect(image);
		if (format == null) throw new BusinessRuleException("The image is not a PNG, JPEG, WebP, AVIF or GIF image");
		if (format == ImageContent.Format.PNG || format == ImageContent.Format.JPEG) return image;
		try {
			var size = ImageContent.dimensions(image);
			if ((long) size.width() * size.height() > MAX_PIXELS) {
				throw new BusinessRuleException("The image is larger than 40 million pixels");
			}
			return SandboxedHtmlRenderer.imageToPng(image, format.mediaType(), MAX_PIXELS);
		} catch (IllegalArgumentException undecodable) {
			throw new BusinessRuleException("The " + format + " image is damaged and cannot be read");
		} catch (PlaywrightException failure) {
			log.warn("Chromium could not convert a {} image", format, failure);
			throw new BusinessRuleException("The " + format + " image could not be converted");
		}
	}
}
