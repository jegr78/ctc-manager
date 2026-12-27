package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;

import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ChromiumPngConverterTest {

	private final ChromiumPngConverter converter = new ChromiumPngConverter();

	static Stream<byte[]> readableByJava() {
		return Stream.of(TestImages.png(64, 48), TestImages.jpeg(64, 48), "GIF89a".getBytes(StandardCharsets.US_ASCII));
	}

	@ParameterizedTest
	@MethodSource("readableByJava")
	void givenFormatJavaReads_whenToPng_thenReturnedUnchangedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when
			byte[] result = converter.toPng(image);

			// then
			assertThat(result).isSameAs(image);
			playwright.verifyNoInteractions();
		}
	}

	static Stream<byte[]> tooLarge() {
		return Stream.of(TestImages.webpExtended(8000, 5001),
				TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(65536, 65536)),
				TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(16_385, 10)),
				TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(10, 16_385)));
	}

	@ParameterizedTest
	@MethodSource("tooLarge")
	void givenHeaderAboveTheSizeLimits_whenToPng_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.toPng(image))
					.isInstanceOf(BusinessRuleException.class).hasMessageContaining("too large");
			playwright.verifyNoInteractions();
		}
	}

	static Stream<byte[]> unreadable() {
		return Stream.of(new byte[0], "not an image".getBytes(StandardCharsets.US_ASCII), TestImages.ftyp("avif"));
	}

	@ParameterizedTest
	@MethodSource("unreadable")
	void givenUnknownContentOrHeaderWithoutSize_whenToPng_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.toPng(image)).isInstanceOf(BusinessRuleException.class);
			playwright.verifyNoInteractions();
		}
	}

	static Stream<byte[]> animated() {
		return Stream.of(TestImages.fixture("animated.webp"), TestImages.fixture("animated.avif"), TestImages.ftyp("avis", "avif"));
	}

	@ParameterizedTest
	@MethodSource("animated")
	void givenAnimatedImage_whenToPng_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.toPng(image))
					.isInstanceOf(BusinessRuleException.class).hasMessage("Animated WebP and AVIF images cannot be converted");
			playwright.verifyNoInteractions();
		}
	}

	static Stream<RuntimeException> startFailures() {
		return Stream.of(new PlaywrightException("no browser"), new RuntimeException("Failed to create driver"));
	}

	@ParameterizedTest
	@MethodSource("startFailures")
	void givenBrowserThatCannotStart_whenToPng_thenBusinessRuleException(RuntimeException failure) {
		// given
		byte[] image = TestImages.fixture("opaque.webp");
		try (var playwright = mockStatic(Playwright.class)) {
			playwright.when(() -> Playwright.create(any())).thenThrow(failure);

			// when / then
			assertThatThrownBy(() -> converter.toPng(image))
					.isInstanceOf(BusinessRuleException.class).hasMessageContaining("could not be converted");
		}
	}

	static Stream<byte[]> aboveTheGivenSide() {
		return Stream.of(TestImages.png(4097, 10), TestImages.png(10, 4097), TestImages.jpeg(4097, 10), TestImages.webpExtended(4097, 10),
				TestImages.webpLossy(10, 4097), TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(4097, 10)));
	}

	@ParameterizedTest
	@MethodSource("aboveTheGivenSide")
	void givenHeaderAboveTheGivenSide_whenReencode_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
					.hasMessage("The image is too large; the limit is 4096 pixels per side");
			playwright.verifyNoInteractions();
		}
	}

	@Test
	void givenGenerousSideLimit_whenReencode_thenTheLimitsOfTheConversionStillApply() {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(TestImages.png(16_385, 10), Integer.MAX_VALUE, 1024))
					.isInstanceOf(BusinessRuleException.class).hasMessageContaining("too large");
			assertThatThrownBy(() -> converter.reencode(TestImages.png(8000, 5001), 16_000, 1024))
					.isInstanceOf(BusinessRuleException.class).hasMessageContaining("too large");
			playwright.verifyNoInteractions();
		}
	}

	static Stream<byte[]> neitherStillNorSupported() {
		return Stream.concat(Stream.concat(unreadable(), animated()), Stream.of("GIF89a".getBytes(StandardCharsets.US_ASCII),
				"<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.US_ASCII),
				TestImages.animated(TestImages.png(64, 48))));
	}

	@ParameterizedTest
	@MethodSource("neitherStillNorSupported")
	void givenGifAnimatedOrUnknownContent_whenReencode_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class);
			playwright.verifyNoInteractions();
		}
	}

	@Test
	void givenJpegWithMoreThanAHundredScans_whenConverting_thenRejectedWithoutBrowser() {
		// given
		byte[] image = TestImages.jpegWithScans(101);
		byte[] allowed = TestImages.jpegWithScans(100);
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
					.hasMessage("The JPEG image has more than 100 scans");
			assertThatThrownBy(() -> converter.toPng(image)).isInstanceOf(BusinessRuleException.class)
					.hasMessage("The JPEG image has more than 100 scans");
			assertThat(converter.toPng(allowed)).isSameAs(allowed);
			playwright.verifyNoInteractions();
		}
	}

	@ParameterizedTest
	@MethodSource("startFailures")
	void givenBrowserThatCannotStart_whenConverting_thenTheImageIsNotBlamed(RuntimeException failure) {
		// given
		byte[] image = TestImages.fixture("opaque.webp");
		try (var playwright = mockStatic(Playwright.class)) {
			playwright.when(() -> Playwright.create(any())).thenThrow(failure);

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(ConversionUnavailableException.class);
			assertThatThrownBy(() -> converter.toPng(image)).isInstanceOf(ConversionUnavailableException.class);
		}
	}
}
