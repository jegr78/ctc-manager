package org.ctc.admin.service;

import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.TimeoutError;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleSupplier;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.AvifGuard;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.ImagePixels;
import org.ctc.domain.service.PngConverter;
import org.ctc.domain.service.UncheckableAvifException;
import org.springframework.stereotype.Component;

/** Converts images through the bundled Chromium, which decodes WebP and AVIF with transparency. */
@Slf4j
@Component
public class ChromiumPngConverter implements PngConverter {

	private static final int MAX_SIDE = 16_384;
	/** Every scan repaints the whole picture; ordinary progressive files have about ten. */
	private static final int MAX_JPEG_SCANS = 100;
	static final Duration DEADLINE = Duration.ofSeconds(60);
	static final Duration REENCODE_DEADLINE = Duration.ofSeconds(15);

	private static final String NATURAL_SIZE = "() => [document.images[0].naturalWidth, document.images[0].naturalHeight]";

	/**
	 * Decodes every pixel; {@code img.decode()} also accepts damaged images that paint nothing. Chromium makes no bitmap
	 * of an AVIF with halved horizontal colors (4:2:2) although it paints it, so such a file only has to paint something.
	 */
	private static final String DECODE = """
			() => {
				const image = document.images[0];
				const show = size => {
					image.hidden = false;
					return size;
				};
				const painted = () => {
					if (!image.src.startsWith('data:image/avif')) return false;
					const canvas = new OffscreenCanvas(256, 256).getContext('2d');
					canvas.drawImage(image, 0, 0, 256, 256);
					return canvas.getImageData(0, 0, 256, 256).data.some(value => value > 0);
				};
				return createImageBitmap(image).then(bitmap => {
					const size = [bitmap.width, bitmap.height];
					bitmap.close();
					return show(size);
				}, () => painted() ? show([image.naturalWidth, image.naturalHeight]) : [0, 0]).catch(() => [0, 0]);
			}""";

	private final String decodeScript;
	private final Duration deadline;
	private final Duration reencodeDeadline;

	public ChromiumPngConverter() {
		this(DECODE, DEADLINE, REENCODE_DEADLINE);
	}

	ChromiumPngConverter(String decodeScript, Duration deadline, Duration reencodeDeadline) {
		this.decodeScript = decodeScript;
		this.deadline = deadline;
		this.reencodeDeadline = reencodeDeadline;
	}

	@Override
	public byte[] toPng(byte[] image) {
		if (ImageContent.isGif(image)) return image;
		var format = ImageContent.detect(image);
		if (format == null) throw new BusinessRuleException("The image is not a PNG, JPEG, WebP, AVIF or GIF image");
		requireAllowedScans(image);
		if (format == ImageContent.Format.PNG || format == ImageContent.Format.JPEG) return image;
		if (ImageContent.isAnimated(image)) throw new BusinessRuleException("Animated WebP and AVIF images cannot be converted");
		requireAllowedSize(declaredSize(image), MAX_SIDE);
		if (format == ImageContent.Format.AVIF) requireAllowedPictures(image, MAX_SIDE);
		else ImagePixels.requireAllowed(image);
		var browserStarted = new AtomicBoolean();
		try {
			return render(image, format, MAX_SIDE, MAX_SIDE, deadline, browserStarted);
		} catch (BusinessRuleException rejected) {
			throw rejected;
		} catch (RuntimeException failure) {
			log.warn("Chromium could not convert a {} image", format, failure);
			throw explained(failure, format, browserStarted.get());
		}
	}

	@Override
	public byte[] reencode(byte[] image, int maxSide, int maxResultSide) {
		var format = ImageContent.detect(image);
		if (format == null) throw new BusinessRuleException("The image is not a PNG, JPEG, WebP or plain AVIF image. Save it in one of these formats.");
		if (ImageContent.isAnimated(image) || ImageContent.isAnimatedPng(image)) throw new BusinessRuleException("Animated images are not supported");
		int inputSide = Math.min(maxSide, MAX_SIDE);
		var browserStarted = new AtomicBoolean();
		try {
			requireAllowedScans(image);
			if (format == ImageContent.Format.AVIF) requireAllowedPictures(image, inputSide);
			else {
				requireAllowedSize(declaredSize(image), inputSide);
				ImagePixels.requireAllowed(image);
			}
			return render(image, format, inputSide, maxResultSide, reencodeDeadline, browserStarted);
		} catch (BusinessRuleException rejected) {
			log.info("Refused a {} image: {}", format, rejected.getMessage());
			throw rejected;
		} catch (RuntimeException failure) {
			if (browserStarted.get()) {
				log.warn("Chromium could not convert an untrusted {} image: {}", format, failure.getClass().getSimpleName());
			} else {
				log.warn("Chromium did not start to convert a {} image", format, failure);
			}
			boolean tookTooLong = browserStarted.get() && failure instanceof TimeoutError;
			throw tookTooLong ? explained(failure, format, true) : new ConversionUnavailableException("The " + format + " image could not be converted");
		}
	}

	private static BusinessRuleException explained(RuntimeException failure, ImageContent.Format format, boolean browserStarted) {
		if (!browserStarted) return new ConversionUnavailableException("The " + format + " image could not be converted");
		if (failure instanceof TimeoutError) return new BusinessRuleException("The conversion of the " + format + " image took too long");
		return new BusinessRuleException("The " + format + " image could not be converted");
	}

	private byte[] render(byte[] image, ImageContent.Format format, int maxSide, int maxResultSide, Duration limit, AtomicBoolean browserStarted) {
		String html = """
				<!DOCTYPE html>
				<html><head><style>
				html, body { margin: 0; background: transparent; }
				img { width: 100vw; height: 100vh; }
				img:not([hidden]) { display: block; }
				</style></head><body><img hidden src="data:""" + format.mediaType() + ";base64,"
				+ Base64.getEncoder().encodeToString(image) + "\"></body></html>";
		long end = System.nanoTime() + limit.toNanos();
		DoubleSupplier remaining = () -> remainingMillis(end);
		// Later than Playwright's own timeouts, so that a slow image is still told from a dead browser.
		return SandboxedHtmlRenderer.inSandbox(1, 1, new BrowserType.LaunchOptions().setTimeout(remaining.getAsDouble()), limit.plusSeconds(1), page -> {
			browserStarted.set(true);
			page.setContent(html, new Page.SetContentOptions().setTimeout(remaining.getAsDouble()));
			requireAllowedSize(size(page, NATURAL_SIZE, remaining), maxSide);
			var decoded = size(page, decodeScript, remaining);
			requireAllowedSize(decoded, maxSide);
			var result = shrunk(decoded, maxResultSide);
			page.setViewportSize(result.width(), result.height());
			return page.screenshot(new Page.ScreenshotOptions().setOmitBackground(true).setTimeout(remaining.getAsDouble()));
		});
	}

	private static ImageContent.Dimensions shrunk(ImageContent.Dimensions size, int maxSide) {
		double factor = Math.min(1, (double) maxSide / Math.max(size.width(), size.height()));
		return new ImageContent.Dimensions(Math.max(1, (int) Math.round(size.width() * factor)), Math.max(1, (int) Math.round(size.height() * factor)));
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

	private static void requireAllowedScans(byte[] image) {
		if (ImageContent.jpegScans(image) > MAX_JPEG_SCANS) {
			throw new BusinessRuleException("The JPEG image has more than " + MAX_JPEG_SCANS + " scans");
		}
	}

	/** The browser reports the size of the container, so only the image data shows what it will decode. */
	private static void requireAllowedPictures(byte[] image, int maxSide) {
		AvifGuard.Pictures pictures;
		try {
			pictures = AvifGuard.inspect(image);
		} catch (UncheckableAvifException unknown) {
			log.info("An AVIF image cannot be checked: {}", unknown.getMessage());
			throw new BusinessRuleException("This AVIF image is damaged or of a kind that cannot be checked. Save it as a plain AVIF, PNG, JPEG or WebP image.");
		}
		requireAllowedSize(new ImageContent.Dimensions(pictures.widest(), pictures.highest()), maxSide);
		long allowedArea = Math.min(ImagePixels.MAX_PIXELS, (long) maxSide * maxSide);
		if (pictures.largestArea() > allowedArea || pictures.totalArea() > 2 * allowedArea) {
			throw new BusinessRuleException("The image is too large; its parts have too many pixels together");
		}
	}

	private static ImageContent.Dimensions declaredSize(byte[] image) {
		try {
			return ImageContent.dimensions(image);
		} catch (IllegalArgumentException unreadable) {
			throw new BusinessRuleException("The image is damaged and cannot be read");
		}
	}

	private static void requireAllowedSize(ImageContent.Dimensions size, int maxSide) {
		if (size.width() <= 0 || size.height() <= 0) throw new BusinessRuleException("The image is damaged and cannot be read");
		if (size.width() > maxSide || size.height() > maxSide) {
			throw new BusinessRuleException("The image is too large; the limit is " + maxSide + " pixels per side");
		}
		if ((long) size.width() * size.height() > ImagePixels.MAX_PIXELS) {
			throw new BusinessRuleException(ImagePixels.TOO_LARGE);
		}
	}
}
