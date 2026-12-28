package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.assertj.core.data.Offset;
import org.ctc.admin.service.ChromiumPngConverter;
import org.ctc.admin.service.PngConverterFixtures;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.ImageContent;
import org.ctc.testsupport.SandboxBrowser;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@Tag("e2e")
class ChromiumPngConverterE2ETest {

	private final ChromiumPngConverter converter = new ChromiumPngConverter();

	@ParameterizedTest
	@ValueSource(strings = {"alpha.webp", "alpha.avif"})
	void givenTransparentImage_whenToPng_thenPngKeepsSizeAndTransparency(String fixture) throws Exception {
		// given
		byte[] image = TestImages.fixture(fixture);

		// when
		byte[] png = converter.toPng(image);

		// then
		assertThat(ImageContent.detect(png)).isEqualTo(ImageContent.Format.PNG);
		var decoded = ImageIO.read(new ByteArrayInputStream(png));
		assertThat(decoded.getWidth()).isEqualTo(64);
		assertThat(decoded.getHeight()).isEqualTo(48);
		assertThat(new Color(decoded.getRGB(5, 24), true).getAlpha()).as("alpha in the left half").isZero();
		var right = new Color(decoded.getRGB(50, 24), true);
		assertThat(right.getAlpha()).as("alpha in the right half").isEqualTo(255);
		assertThat(right.getRed()).isCloseTo(0xff, Offset.offset(6));
		assertThat(right.getGreen()).isCloseTo(0xdd, Offset.offset(6));
		assertThat(right.getBlue()).isCloseTo(0x00, Offset.offset(6));
	}

	static Stream<Named<byte[]>> damaged() {
		byte[] webp = TestImages.fixture("opaque.webp");
		byte[] garbled = webp.clone();
		for (int i = webp.length * 40 / 100; i < webp.length; i++) garbled[i] = (byte) (i * 37);
		byte[] alphaAvif = TestImages.fixture("alpha.avif");
		byte[] avif = TestImages.fixture("opaque.avif");
		return Stream.of(
				Named.of("WebP that paints no pixel", garbled),
				Named.of("AVIF that paints no pixel", Arrays.copyOf(alphaAvif, alphaAvif.length * 95 / 100)),
				Named.of("truncated WebP", Arrays.copyOf(webp, webp.length / 2)),
				Named.of("truncated AVIF", Arrays.copyOf(avif, avif.length * 85 / 100)));
	}

	@ParameterizedTest
	@MethodSource("damaged")
	void givenDamagedDataBehindValidHeader_whenToPng_thenRejected(byte[] image) {
		// given
		assertThat(ImageContent.dimensions(image)).as("the header stays readable").isEqualTo(new ImageContent.Dimensions(64, 48));

		// when / then
		assertThatThrownBy(() -> converter.toPng(image))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("damaged");
	}

	@ParameterizedTest
	@ValueSource(strings = {"() => new Promise(() => {})", "() => { while (true) { } }"})
	@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void givenDecodingThatNeverFinishes_whenToPng_thenRejectedAtTheDeadlineAndBrowserEnds(String script) {
		// given
		var hanging = PngConverterFixtures.decodingWith(script, Duration.ofSeconds(8));
		var before = ProcessHandle.current().descendants().collect(Collectors.toSet());
		long start = System.nanoTime();

		// when / then
		assertThatThrownBy(() -> hanging.toPng(TestImages.fixture("opaque.webp")))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("took too long");
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(ProcessHandle.current().descendants())
				.as("processes left by the conversion").isSubsetOf(before));
	}

	static Stream<Named<byte[]>> stillImages() throws IOException {
		return Stream.of(Named.of("PNG", halfYellow("png")), Named.of("JPEG", halfYellow("jpg")),
				Named.of("WebP", TestImages.fixture("alpha.webp")), Named.of("AVIF", TestImages.fixture("alpha.avif")));
	}

	@ParameterizedTest
	@MethodSource("stillImages")
	void givenStillImageWithForeignDataAtItsEnd_whenReencode_thenANewPngHoldsOnlyThePicture(byte[] image) throws IOException {
		// given
		byte[] foreign = "<script>foreign</script>".getBytes(StandardCharsets.US_ASCII);

		// when
		byte[] png = converter.reencode(TestImages.concat(image, foreign), 64, 64);

		// then
		assertThat(ImageContent.detect(png)).isEqualTo(ImageContent.Format.PNG);
		assertThat(new String(png, StandardCharsets.ISO_8859_1)).doesNotContain("foreign");
		var decoded = ImageIO.read(new ByteArrayInputStream(png));
		assertThat(decoded.getWidth()).isEqualTo(64);
		assertThat(decoded.getHeight()).isEqualTo(48);
		if (ImageContent.detect(image) != ImageContent.Format.JPEG) {
			assertThat(new Color(decoded.getRGB(5, 24), true).getAlpha()).as("alpha in the left half").isZero();
		}
		var right = new Color(decoded.getRGB(50, 24), true);
		assertThat(right.getAlpha()).as("alpha in the right half").isEqualTo(255);
		assertThat(right.getRed()).isCloseTo(0xff, Offset.offset(6));
		assertThat(right.getGreen()).isCloseTo(0xdd, Offset.offset(6));
		assertThat(right.getBlue()).isCloseTo(0x00, Offset.offset(6));
	}

	static Stream<Named<byte[]>> damagedInAnyFormat() throws IOException {
		byte[] png = halfYellow("png");
		byte[] jpeg = halfYellow("jpg");
		return Stream.concat(damaged(), Stream.of(
				Named.of("truncated PNG", Arrays.copyOf(png, png.length / 2)),
				Named.of("truncated JPEG", Arrays.copyOf(jpeg, jpeg.length * 70 / 100)),
				Named.of("PNG header without data", TestImages.png(64, 48)),
				Named.of("JPEG header without data", TestImages.jpeg(64, 48))));
	}

	@ParameterizedTest
	@MethodSource("damagedInAnyFormat")
	void givenDamagedDataBehindValidHeader_whenReencode_thenRejected(byte[] image) {
		// when / then
		assertThatThrownBy(() -> converter.reencode(image, 4096, 1024))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("damaged");
	}

	@ParameterizedTest
	@ValueSource(strings = {"libaom-8bit-420", "libaom-8bit-422", "libaom-8bit-444", "libaom-10bit-420", "libaom-10bit-422", "libaom-10bit-444",
			"libaom-12bit-420", "libaom-12bit-422", "libaom-12bit-444", "libaom-alpha", "libaom-premultiplied", "libaom-grid", "libaom-thumbnail",
			"libaom-two-images", "svt-8bit", "svt-10bit", "apple-alpha"})
	void givenAvifOfARealEncoder_whenReencode_thenItIsConverted(String name) throws IOException {
		// when
		byte[] png = converter.reencode(TestImages.fixture("avif/" + name + ".avif"), 4096, 1024);

		// then
		assertThat(ImageContent.dimensions(png)).isIn(new ImageContent.Dimensions(97, 61), new ImageContent.Dimensions(98, 62));
		if (name.contains("bit-")) {
			var decoded = ImageIO.read(new ByteArrayInputStream(png));
			assertThat(new Color(decoded.getRGB(48, 2)).getRed()).as("red at the top").isGreaterThan(200);
			assertThat(new Color(decoded.getRGB(48, 58)).getBlue()).as("blue at the bottom").isGreaterThan(200);
		}
	}

	@Test
	void givenJpegLargerThanItsFirstHeaderSeemsToSay_whenReencode_thenRejectedBeforeDecoding() throws IOException {
		// given
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(4097, 100, BufferedImage.TYPE_INT_RGB), "jpg", out);
		byte[] image = TestImages.jpegWithHiddenSize(out.toByteArray());
		assertThat(ImageContent.dimensions(image)).as("the size the server reads").isEqualTo(new ImageContent.Dimensions(64, 48));
		var neverDecoding = PngConverterFixtures.decodingWith("() => { throw new Error('decoded') }", Duration.ofSeconds(30));

		// when / then
		assertThatThrownBy(() -> neverDecoding.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
				.hasMessage("The image is too large; the limit is 4096 pixels per side");
	}

	@ParameterizedTest
	@CsvSource({"32,24", "63,48", "4000,4000"})
	void givenWebpWithAnotherCanvasThanItsPicture_whenReencode_thenRejected(int width, int height) {
		// given
		byte[] image = TestImages.webpWithCanvas(TestImages.fixture("opaque.webp"), width, height);
		assertThat(ImageContent.dimensions(image)).isEqualTo(new ImageContent.Dimensions(width, height));

		// when / then
		assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class)
				.isNotInstanceOf(ConversionUnavailableException.class);
	}

	@ParameterizedTest
	@CsvSource({"4000, damaged", "16000, larger than 40 megapixels"})
	void givenPngWithASecondHeader_whenReencode_thenRejected(int side, String reason) throws IOException {
		// given
		byte[] image = TestImages.pngWithSecondSize(halfYellow("png"), side, side);

		// when / then
		assertThatThrownBy(() -> converter.reencode(image, 4096, 1024)).isInstanceOf(BusinessRuleException.class).hasMessageContaining(reason);
	}

	/** The browser can die while Playwright opens the page, a call without a timeout. */
	@RepeatedTest(3)
	@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void givenBrowserThatDiesDuringTheConversion_whenReencode_thenTheImageIsNotBlamedAndTheNextOneIsConverted() throws Exception {
		// given
		var hanging = PngConverterFixtures.decodingWith("() => new Promise(() => {})", Duration.ofSeconds(10));
		try (var worker = Executors.newSingleThreadExecutor()) {
			var conversion = worker.submit(() -> hanging.reencode(TestImages.fixture("opaque.webp"), 4096, 1024));

			// when
			await().atMost(Duration.ofSeconds(20)).until(SandboxBrowser::opensPage);
			var processes = SandboxBrowser.processes();
			SandboxBrowser.kill();

			// then
			assertThatThrownBy(() -> conversion.get(20, TimeUnit.SECONDS)).hasCauseInstanceOf(ConversionUnavailableException.class);
			await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(processes).as("processes left behind").noneMatch(ProcessHandle::isAlive));
			byte[] next = worker.submit(() -> converter.reencode(TestImages.fixture("opaque.webp"), 4096, 1024)).get(20, TimeUnit.SECONDS);
			assertThat(ImageContent.detect(next)).as("the next conversion").isEqualTo(ImageContent.Format.PNG);
		}
	}

	@Test
	void givenImageAtTheGivenSide_whenReencode_thenItKeepsItsSize() throws IOException {
		// given
		var out = new ByteArrayOutputStream();
		ImageIO.write(new BufferedImage(4096, 4096, BufferedImage.TYPE_INT_RGB), "png", out);

		// when
		byte[] png = converter.reencode(out.toByteArray(), 4096, 4096);

		// then
		assertThat(ImageContent.dimensions(png)).isEqualTo(new ImageContent.Dimensions(4096, 4096));
	}

	@ParameterizedTest
	@CsvSource({"2000,1500,1024,768", "300,4000,77,1024", "4096,1,1024,1", "1024,1000,1024,1000", "40,30,40,30"})
	void givenOutputLimit_whenReencode_thenLargerImagesShrinkInProportionAndSmallerOnesStay(int width, int height, int newWidth, int newHeight)
			throws IOException {
		// given
		var picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		var graphics = picture.createGraphics();
		graphics.setColor(new Color(0xff, 0xdd, 0x00));
		graphics.fillRect(width / 2, 0, width - width / 2, height);
		graphics.dispose();
		var out = new ByteArrayOutputStream();
		ImageIO.write(picture, "png", out);

		// when
		byte[] png = converter.reencode(out.toByteArray(), 4096, 1024);

		// then
		var decoded = ImageIO.read(new ByteArrayInputStream(png));
		assertThat(ImageContent.dimensions(png)).isEqualTo(new ImageContent.Dimensions(newWidth, newHeight));
		assertThat(new Color(decoded.getRGB(newWidth / 4, newHeight / 2), true).getAlpha()).as("alpha in the left half").isZero();
		var right = new Color(decoded.getRGB(newWidth * 3 / 4, newHeight / 2), true);
		assertThat(right.getAlpha()).as("alpha in the right half").isEqualTo(255);
		assertThat(right.getGreen()).isCloseTo(0xdd, Offset.offset(6));
	}

	@Test
	@Timeout(value = 40, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	@ExtendWith(OutputCaptureExtension.class)
	void givenDecodingThatNeverFinishes_whenReencode_thenItEndsAfterFifteenSecondsWithOneLogLine(CapturedOutput output) {
		// given
		var hanging = PngConverterFixtures.decodingWith("() => new Promise(() => {})");
		long start = System.nanoTime();

		// when / then
		assertThatThrownBy(() -> hanging.reencode(TestImages.fixture("opaque.webp"), 4096, 1024))
				.isInstanceOf(ConversionTimeoutException.class).hasMessageContaining("took too long");
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(10), Duration.ofSeconds(20));
		assertThat(converterLines(output)).hasSize(1);
		assertThat(output.getAll()).doesNotContain("\tat org.ctc");
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void givenDamagedImage_whenReencode_thenOneLineWithoutStackTraceIsLogged(CapturedOutput output) {
		// given
		byte[] webp = TestImages.fixture("opaque.webp");
		var logger = (Logger) LoggerFactory.getLogger(ChromiumPngConverter.class);
		var level = logger.getLevel();
		logger.setLevel(Level.INFO);

		// when
		try {
			assertThatThrownBy(() -> converter.reencode(Arrays.copyOf(webp, webp.length / 2), 4096, 1024)).isInstanceOf(BusinessRuleException.class);
		} finally {
			logger.setLevel(level);
		}

		// then
		assertThat(converterLines(output)).singleElement(InstanceOfAssertFactories.STRING).contains("WEBP", "damaged");
		assertThat(output.getAll()).doesNotContain("\tat org.ctc");
	}

	@Test
	void givenPhotoWithAnOrientation_whenReencode_thenThePictureStandsUpright() throws Exception {
		// when
		var upright = ImageIO.read(new ByteArrayInputStream(converter.reencode(TestImages.turned(halfYellow("jpg")), 4096, 1024)));

		// then
		assertThat(upright.getWidth()).isEqualTo(48);
		assertThat(upright.getHeight()).isEqualTo(64);
		assertThat(new Color(upright.getRGB(24, 60)).getRed()).as("the yellow right half is below").isGreaterThan(200);
		assertThat(new Color(upright.getRGB(24, 4)).getRed()).isLessThan(60);
	}

	private static List<String> converterLines(CapturedOutput output) {
		return output.getAll().lines().filter(line -> line.contains("ChromiumPngConverter")).toList();
	}

	/** A 64x48 image that is yellow on the right; the left is transparent where the format allows it. */
	private static byte[] halfYellow(String format) throws IOException {
		boolean transparent = "png".equals(format);
		var picture = new BufferedImage(64, 48, transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
		var graphics = picture.createGraphics();
		graphics.setColor(new Color(0xff, 0xdd, 0x00));
		graphics.fillRect(32, 0, 32, 48);
		graphics.dispose();
		var out = new ByteArrayOutputStream();
		assertThat(ImageIO.write(picture, format, out)).isTrue();
		return out.toByteArray();
	}
}
