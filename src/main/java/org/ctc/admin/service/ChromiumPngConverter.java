package org.ctc.admin.service;

import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.TimeoutError;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.function.DoubleSupplier;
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
	private static final int MAX_SIDE = 16_384;
	private static final Duration DEADLINE = Duration.ofSeconds(60);

	private static final String NATURAL_SIZE = "() => [document.images[0].naturalWidth, document.images[0].naturalHeight]";

	/** Decodes every pixel; {@code img.decode()} also accepts damaged images that paint nothing. */
	private static final String DECODE = """
			() => createImageBitmap(document.images[0]).then(bitmap => {
				const size = [bitmap.width, bitmap.height];
				bitmap.close();
				document.images[0].hidden = false;
				return size;
			}, () => [0, 0])""";

	private final String decodeScript;
	private final Duration deadline;

	public ChromiumPngConverter() {
		this(DECODE, DEADLINE);
	}

	ChromiumPngConverter(String decodeScript, Duration deadline) {
		this.decodeScript = decodeScript;
		this.deadline = deadline;
	}

	@Override
	public byte[] toPng(byte[] image) {
		if (ImageContent.isGif(image)) return image;
		var format = ImageContent.detect(image);
		if (format == null) throw new BusinessRuleException("The image is not a PNG, JPEG, WebP, AVIF or GIF image");
		if (format == ImageContent.Format.PNG || format == ImageContent.Format.JPEG) return image;
		if (ImageContent.isAnimated(image)) throw new BusinessRuleException("Animated WebP and AVIF images cannot be converted");
		requireAllowedSize(declaredSize(image));
		try {
			return render(image, format);
		} catch (BusinessRuleException rejected) {
			throw rejected;
		} catch (TimeoutError slow) {
			log.warn("Chromium did not convert a {} image within {}", format, deadline, slow);
			throw new BusinessRuleException("The conversion of the " + format + " image took too long");
		} catch (RuntimeException failure) {
			log.warn("Chromium could not convert a {} image", format, failure);
			throw new BusinessRuleException("The " + format + " image could not be converted");
		}
	}

	private byte[] render(byte[] image, ImageContent.Format format) {
		String html = """
				<!DOCTYPE html>
				<html><head><style>
				html, body { margin: 0; background: transparent; }
				img { width: 100vw; height: 100vh; }
				img:not([hidden]) { display: block; }
				</style></head><body><img hidden src="data:""" + format.mediaType() + ";base64,"
				+ Base64.getEncoder().encodeToString(image) + "\"></body></html>";
		long end = System.nanoTime() + deadline.toNanos();
		DoubleSupplier remaining = () -> remainingMillis(end);
		return SandboxedHtmlRenderer.inSandbox(1, 1, new BrowserType.LaunchOptions().setTimeout(remaining.getAsDouble()), page -> {
			page.setContent(html, new Page.SetContentOptions().setTimeout(remaining.getAsDouble()));
			requireAllowedSize(size(page, NATURAL_SIZE, remaining));
			var decoded = size(page, decodeScript, remaining);
			requireAllowedSize(decoded);
			page.setViewportSize(decoded.width(), decoded.height());
			return page.screenshot(new Page.ScreenshotOptions().setOmitBackground(true).setTimeout(remaining.getAsDouble()));
		});
	}

	/** Uses {@code waitForFunction}, because {@code evaluate} has no timeout; the script must not return a falsy value. */
	private static ImageContent.Dimensions size(Page page, String script, DoubleSupplier remaining) {
		var handle = page.waitForFunction(script, null, new Page.WaitForFunctionOptions().setTimeout(remaining.getAsDouble()));
		if (handle.jsonValue() instanceof List<?> size && size.size() == 2
				&& size.get(0) instanceof Number width && size.get(1) instanceof Number height) {
			return new ImageContent.Dimensions(width.intValue(), height.intValue());
		}
		throw new BusinessRuleException("The image is damaged and cannot be read");
	}

	private static double remainingMillis(long end) {
		long millis = Duration.ofNanos(end - System.nanoTime()).toMillis();
		if (millis <= 0) throw new TimeoutError("The conversion deadline has passed");
		return millis;
	}

	private static ImageContent.Dimensions declaredSize(byte[] image) {
		try {
			return ImageContent.dimensions(image);
		} catch (IllegalArgumentException unreadable) {
			throw new BusinessRuleException("The image is damaged and cannot be read");
		}
	}

	private static void requireAllowedSize(ImageContent.Dimensions size) {
		if (size.width() <= 0 || size.height() <= 0) throw new BusinessRuleException("The image is damaged and cannot be read");
		if (size.width() > MAX_SIDE || size.height() > MAX_SIDE || (long) size.width() * size.height() > MAX_PIXELS) {
			throw new BusinessRuleException("The image is too large; the limits are 40 million pixels and " + MAX_SIDE + " pixels per side");
		}
	}
}
