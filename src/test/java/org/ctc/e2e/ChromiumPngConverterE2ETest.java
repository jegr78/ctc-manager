package org.ctc.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.assertj.core.data.Offset;
import org.ctc.admin.service.ChromiumPngConverter;
import org.ctc.admin.service.PngConverterFixtures;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.service.ImageContent;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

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

	@Test
	void givenAvifLargerThanItsHeaderDeclares_whenToPng_thenRejectedAsTooLargeBeforeDecoding() {
		// given
		byte[] image = TestImages.avifWithHiddenSize(8000, 5001);
		assertThat(ImageContent.dimensions(image)).as("the declared size").isEqualTo(new ImageContent.Dimensions(64, 48));
		var neverDecoding = PngConverterFixtures.decodingWith("() => { throw new Error('decoded') }", Duration.ofSeconds(30));

		// when / then
		assertThatThrownBy(() -> neverDecoding.toPng(image))
				.isInstanceOf(BusinessRuleException.class).hasMessageContaining("too large");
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
}
