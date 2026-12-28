package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.TimeoutError;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.testsupport.TestAvif;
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
		return Stream.of(TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(65536, 65536)),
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

	static Stream<byte[]> tooManyPixels() {
		return Stream.of(TestImages.webpExtended(8000, 5001), TestImages.webpWithCanvas(TestImages.webpLossy(16_000, 16_000), 64, 48),
				TestAvif.with(TestAvif.picture(8000, 5001, 8000, 5001)).build());
	}

	@ParameterizedTest
	@MethodSource("tooManyPixels")
	void givenTooManyPixels_whenToPng_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.toPng(image)).isInstanceOf(BusinessRuleException.class)
					.hasMessage("The image is larger than 40 megapixels; make it smaller");
			playwright.verifyNoInteractions();
		}
	}

	@Test
	void givenWebpWithAHugePictureBehindASmallCanvas_whenReencode_thenRejectedWithoutBrowser() {
		// given
		byte[] image = TestImages.webpWithCanvas(TestImages.webpLossy(16_000, 16_000), 64, 48);
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
					.hasMessage("The image is larger than 40 megapixels; make it smaller");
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
				TestImages.webpLossy(10, 4097), TestAvif.with(TestAvif.picture(4097, 10, 4097, 10)).build());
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
					.isInstanceOf(BusinessRuleException.class).hasMessage("The image is larger than 40 megapixels; make it smaller");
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

	static Stream<byte[]> avifThatDecodesToMore() {
		return Stream.of(TestAvif.with(TestAvif.picture(64, 48, 16_000, 16_000)).build(),
				TestAvif.with(TestAvif.picture(64, 48, 64, 48), TestAvif.picture(64, 48, 16_000, 16_000)).build(),
				TestImages.avifWithHiddenSize(8000, 5001));
	}

	@ParameterizedTest
	@MethodSource("avifThatDecodesToMore")
	void givenAvifWithALargerFrameThanStated_whenConverting_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
					.isNotInstanceOf(ConversionUnavailableException.class).hasMessageContaining("another size than it states");
			assertThatThrownBy(() -> converter.toPng(image)).isInstanceOf(BusinessRuleException.class).hasMessageContaining("another size than it states");
			playwright.verifyNoInteractions();
		}
	}

	@Test
	void givenAvifWhosePartsAreTooLarge_whenReencode_thenRejectedWithoutBrowser() {
		// given
		var full = TestAvif.picture(4096, 4096, 4096, 4096);
		byte[] tooManyTiles = TestAvif.with(TestAvif.grid(4096, 4096, 1, 2, 4096, 4096), full, full).tiles(2).build();
		byte[] threePictures = TestAvif.with(full, full, full).build();
		byte[] largeTransparency = TestAvif.with(TestAvif.picture(64, 48, 64, 48), TestAvif.picture(4097, 16, 4097, 16)).build();
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			for (byte[] image : new byte[][] {tooManyTiles, threePictures}) {
				assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
						.hasMessage("The image is too large; its parts have too many pixels together");
			}
			assertThatThrownBy(() -> converter.reencode(largeTransparency, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
					.hasMessage("The image is too large; the limit is 4096 pixels per side");
			playwright.verifyNoInteractions();
		}
	}

	static Stream<byte[]> avifThatCannotBeChecked() {
		return Stream.of(TestAvif.with(TestAvif.picture(64, 48, 64, 48)).brands("avifavis").build(), TestImages.fixture("avif/unsupported-mini.avif"),
				TestAvif.with(TestAvif.picture(64, 48, TestAvif.fullPicture("00001 000000000000 00000 000000000000 00000", "0 00 1 0 0 0 0"))).build(),
				TestAvif.with(TestAvif.picture(64, 48, 64, 48), new TestAvif.Item("tmap", new byte[8], List.of(TestImages.ispe(64, 48)))).build());
	}

	@ParameterizedTest
	@MethodSource("avifThatCannotBeChecked")
	void givenAvifThatCannotBeChecked_whenReencode_thenRejectedWithAdviceAndWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
					.hasMessageContaining("plain AVIF").hasMessageContaining("Save it");
			playwright.verifyNoInteractions();
		}
	}

	@ParameterizedTest
	@MethodSource("avifThatCannotBeChecked")
	void givenAvifThatCannotBeChecked_whenToPng_thenRejectedWithoutBrowser(byte[] image) {
		// given
		try (var playwright = mockStatic(Playwright.class)) {

			// when / then
			assertThatThrownBy(() -> converter.toPng(image)).isInstanceOf(BusinessRuleException.class);
			playwright.verifyNoInteractions();
		}
	}

	@Test
	void givenSlowImageAndBrowserThatClosesEvenLater_whenReencode_thenTheImageIsStillNamedAsTheCause() {
		// given
		var driver = mock(Playwright.class);
		var type = mock(BrowserType.class);
		var browser = mock(Browser.class);
		var context = mock(BrowserContext.class);
		var page = mock(Page.class);
		when(driver.chromium()).thenReturn(type);
		when(type.launch(any())).thenReturn(browser);
		when(browser.newContext(any())).thenReturn(context);
		when(context.newPage()).thenReturn(page);
		when(page.waitForFunction(any(), any(), any())).thenThrow(new TimeoutError("Timeout exceeded"));
		var interrupted = new AtomicBoolean();
		doAnswer(call -> {
			try {
				new CountDownLatch(1).await(5, TimeUnit.SECONDS);
				return null;
			} catch (InterruptedException stopped) {
				interrupted.set(true);
				throw new PlaywrightException("Failed to read message", stopped);
			}
		}).when(browser).close();
		var converter = PngConverterFixtures.decodingWith("() => 1", Duration.ofMillis(200));
		try (var playwright = mockStatic(Playwright.class)) {
			playwright.when(() -> Playwright.create(any())).thenReturn(driver);

			// when / then
			assertThatThrownBy(() -> converter.reencode(TestImages.fixture("opaque.webp"), 4096, 1024))
					.isExactlyInstanceOf(ConversionTimeoutException.class).hasMessageContaining("took too long");
		}
		assertThat(interrupted).as("the guard ended the close").isTrue();
	}
}
