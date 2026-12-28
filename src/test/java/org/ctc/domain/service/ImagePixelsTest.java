package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ImagePixelsTest {

    static Stream<Named<byte[]>> tooLarge() throws IOException {
        return Stream.of(Named.of("PNG", TestImages.png(60_000, 60_000)),
                Named.of("PNG with the longest sides", TestImages.png(Integer.MAX_VALUE, Integer.MAX_VALUE)),
                Named.of("PNG with a second header", TestImages.pngWithSecondSize(real("png"), 60_000, 60_000)),
                Named.of("JPEG", TestImages.jpeg(60_000, 60_000)),
                Named.of("JPEG with a decoy header", TestImages.jpegWithHiddenSize(TestImages.jpeg(60_000, 60_000))),
                Named.of("WebP canvas", TestImages.webpExtended(60_000, 60_000)),
                Named.of("lossy WebP", TestImages.webpLossy(16_000, 16_000)),
                Named.of("lossless WebP", TestImages.webpLossless(16_000, 16_000)),
                Named.of("WebP picture behind a small canvas", TestImages.webpWithCanvas(TestImages.webpLossy(16_000, 16_000), 64, 48)),
                Named.of("WebP animation frame", TestImages.webpAnimation(64, 60_000, 60_000, 64, 48)),
                Named.of("WebP picture of an animation frame", TestImages.webpAnimation(64, 64, 48, 16_000, 16_000)),
                Named.of("AVIF", TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(60_000, 60_000))),
                Named.of("GIF screen", TestImages.gif(60_000, 60_000, 1, 1)),
                Named.of("GIF screen without a frame", Arrays.copyOf(TestImages.gif(60_000, 60_000), 13)),
                Named.of("GIF frame", TestImages.gif(1, 1, 60_000, 60_000)),
                Named.of("second GIF frame", TestImages.gif(1, 1, 1, 1, 60_000, 60_000)));
    }

    @ParameterizedTest
    @MethodSource("tooLarge")
    void givenAHeaderThatClaimsAHugePicture_whenChecked_thenRefused(byte[] image) {
        assertThat(ImagePixels.isTooLarge(image)).isTrue();
        assertThatThrownBy(() -> ImagePixels.requireAllowed(image)).isInstanceOf(BusinessRuleException.class).hasMessage("The image is larger than 40 megapixels");
    }

    @ParameterizedTest
    @CsvSource({"3840, 2160", "7680, 4320", "8000, 5000", "2160, 3840"})
    void givenAScreenshotOrPhotoUpToTheLimit_whenChecked_thenAllowedInEveryFormat(int width, int height) {
        for (byte[] image : new byte[][] {TestImages.png(width, height), TestImages.jpeg(width, height), TestImages.webpExtended(width, height),
                TestImages.webpLossy(width, height), TestImages.webpLossless(width, height), TestImages.gif(width, height, width, height),
                TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(width, height))}) {
            assertThat(ImagePixels.stated(image)).hasValue((long) width * height);
            assertThatCode(() -> ImagePixels.requireAllowed(image)).doesNotThrowAnyException();
        }
        assertThat(ImagePixels.isTooLarge(TestImages.png(8000, 5001))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"opaque.webp", "alpha.webp", "animated.webp", "opaque.avif", "alpha.avif", "animated.avif"})
    void givenARealModernImage_whenChecked_thenItsSizeIsRead(String fixture) {
        assertThat(ImagePixels.stated(TestImages.fixture(fixture))).hasValue(64 * 48);
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg", "gif"})
    void givenARealImage_whenChecked_thenItsSizeIsRead(String format) throws IOException {
        assertThat(ImagePixels.stated(real(format))).hasValue(64 * 48);
    }

    @Test
    void givenDamagedOrForeignData_whenChecked_thenNothingIsThrown() throws IOException {
        // given
        var random = new Random(7);
        var samples = Stream.concat(tooLarge().map(Named::getPayload), Stream.of(real("png"), real("jpg"), real("gif"), TestImages.fixture("opaque.avif"),
                TestImages.fixture("animated.webp"))).toList();

        for (byte[] sample : samples) {
            for (int length = 0; length < Math.min(sample.length, 400); length++) {
                // when / then
                byte[] cut = Arrays.copyOf(sample, length);
                assertThatCode(() -> ImagePixels.stated(cut)).as("first " + length + " bytes").doesNotThrowAnyException();
            }
            for (int round = 0; round < 200; round++) {
                byte[] changed = sample.clone();
                for (int i = 0; i < 4; i++) changed[random.nextInt(changed.length)] = (byte) random.nextInt();
                assertThatCode(() -> ImagePixels.stated(changed)).doesNotThrowAnyException();
            }
        }
        assertThat(ImagePixels.stated(new byte[0])).isEmpty();
        assertThat(ImagePixels.stated("GIF89a".getBytes())).isEmpty();
        assertThat(ImagePixels.stated("%PDF-1.7".getBytes())).isEmpty();
        assertThat(ImagePixels.stated(null)).isEmpty();
    }

    private static byte[] real(String format) throws IOException {
        var out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), format, out)).isTrue();
        return out.toByteArray();
    }
}
