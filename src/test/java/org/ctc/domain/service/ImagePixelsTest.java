package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ImagePixelsTest {

    private static final String DAMAGED = "The image is damaged or of a kind that cannot be checked; save it again as PNG, JPEG or WebP";
    private static final String TOO_LARGE = "The image is larger than 40 megapixels; make it smaller";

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
                Named.of("WebP animation frame", TestImages.webpAnimation(64, 60_000, 60_000, 64, 48, 0)),
                Named.of("WebP picture of an animation frame", TestImages.webpAnimation(64, 64, 48, 16_000, 16_000, 0)),
                Named.of("AVIF", TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(60_000, 60_000))),
                Named.of("PNG header behind the pixels", TestImages.concat(TestImages.pngWithoutPixels(64, 48),
                        TestImages.chunk("IHDR", Arrays.copyOfRange(TestImages.png(60_000, 60_000), 16, 29)))),
                Named.of("JPEG with a second frame header", TestImages.concat(TestImages.jpeg(64, 48), new byte[5], frameHeader(60_000))),
                Named.of("JPEG behind an image of tables", TestImages.concat(new byte[] {-1, (byte) 0xD8, -1, (byte) 0xDB, 0, 3, 0, -1, (byte) 0xD9}, TestImages.jpeg(60_000, 60_000))),
                Named.of("second WebP frame behind padding", TestImages.concat(TestImages.webpAnimation(64, 64, 48, 64, 48, 6), animationFrame(60_000))),
                Named.of("AVIF with several size boxes", TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(64, 48), TestImages.ispe(60_000, 60_000), TestImages.ispe(32, 24))),
                Named.of("AVIF size box with a 64-bit length", TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(64, 48), longSizeBox(60_000))),
                Named.of("AVIF frame larger than stated", TestImages.avifWithHiddenSize(8000, 5001)),
                Named.of("GIF frame behind zero bytes", splice(TestImages.gif(1, 1, 1, 1), new byte[] {0, 0}, frame(60_000))),
                Named.of("small GIF frame far from the corner", splice(TestImages.gif(1, 1), frameAt(22_999, 22_999))),
                Named.of("longer AVIF size box of a layered image", TestImages.concat(layered(64, 48), longerSizeBox(60_000))),
                Named.of("GIF screen", TestImages.gif(60_000, 60_000, 1, 1)),
                Named.of("GIF screen without a frame", Arrays.copyOf(TestImages.gif(60_000, 60_000), 13)),
                Named.of("GIF frame", TestImages.gif(1, 1, 60_000, 60_000)),
                Named.of("second GIF frame", TestImages.gif(1, 1, 1, 1, 60_000, 60_000)));
    }

    @ParameterizedTest
    @MethodSource("tooLarge")
    void givenAHeaderThatClaimsAHugePicture_whenChecked_thenRefused(byte[] image) {
        assertThatThrownBy(() -> ImagePixels.requireAllowed(image)).isInstanceOf(BusinessRuleException.class).hasMessage(TOO_LARGE);
    }

    static Stream<Named<byte[]>> hidingAFrame() {
        byte[] gif = TestImages.gif(1, 1, 1, 1);
        byte[] huge = frame(60_000);
        return Stream.of(Named.of("unknown block", splice(gif, new byte[] {0x55}, huge)),
                Named.of("graphic control without its length", splice(gif, new byte[] {0x21, (byte) 0xF9, 0}, new byte[] {0, 0, 0, 0, 0}, huge)),
                Named.of("graphic control with a longer block", splice(gif, new byte[] {0x21, (byte) 0xF9, 4, 0, 0, 0, 0, 20}, huge, new byte[30])),
                Named.of("plain text with a short block", splice(gif, new byte[] {0x21, 1, 1, 0, 0}, huge)),
                Named.of("application without its length", splice(gif, new byte[] {0x21, (byte) 0xFF, 0, 20}, huge, new byte[30])),
                Named.of("no frame at all", new byte[] {'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0, 0, 0, 0x3B}),
                Named.of("only a signature", "GIF89a".getBytes()));
    }

    @ParameterizedTest
    @MethodSource("hidingAFrame")
    void givenAGifWhoseBlocksCannotBeFollowed_whenChecked_thenRefused(byte[] image) {
        assertThat(ImagePixels.problem(image)).isEqualTo(DAMAGED);
    }

    @Test
    void givenAnAvifWithAnotherSizeThanItStates_whenChecked_thenRefused() {
        // given
        byte[] image = TestImages.fixture("opaque.avif");
        int box = new String(image, StandardCharsets.ISO_8859_1).indexOf("ispe");
        image[box + 11] = 32;

        // when / then
        assertThat(ImagePixels.problem(image)).isEqualTo("The AVIF image holds a picture of another size than it states");
    }

    @Test
    void givenThousandsOfNestedWebpFrames_whenChecked_thenRefused() {
        // given
        byte[] image = Arrays.copyOf(TestImages.webpAnimation(64, 64, 48, 64, 48, 0), 30 + 400_000 * 24);
        for (int chunk = 30; chunk < image.length; chunk += 24) {
            int size = image.length - chunk - 8;
            System.arraycopy(new byte[] {'A', 'N', 'M', 'F', (byte) size, (byte) (size >> 8), (byte) (size >> 16), 0}, 0, image, chunk, 8);
            System.arraycopy(new byte[] {63, 0, 0, 47, 0, 0}, 0, image, chunk + 14, 6);
        }

        // when / then
        assertThat(ImagePixels.problem(image)).isEqualTo(DAMAGED);
    }

    static Stream<Named<byte[]>> avifThatCannotBeRead() {
        byte[] hidden = TestAvif.still(16_000, 16_000);
        return Stream.of(Named.of("unknown box", TestAvif.with(TestAvif.picture(64, 48, hidden)).beforeMeta(TestAvif.box("test")).build()),
                Named.of("unknown property", TestAvif.with(new TestAvif.Item("av01", hidden,
                        List.of(TestImages.ispe(64, 48), TestAvif.configuration(), TestAvif.box("test")))).build()),
                Named.of("animation without a movie", TestAvif.with(TestAvif.picture(64, 48, hidden)).brands("avifavis").build()),
                Named.of("tone map", TestAvif.with(TestAvif.picture(64, 48, 64, 48), new TestAvif.Item("tmap", new byte[8], List.of(TestImages.ispe(64, 48)))).build()),
                Named.of("only a size", TestImages.concat(TestImages.ftyp("avif"), TestImages.ispe(64, 48))));
    }

    @ParameterizedTest
    @MethodSource("avifThatCannotBeRead")
    void givenAnAvifThatCannotBeRead_whenChecked_thenRefused(byte[] image) {
        assertThat(ImagePixels.problem(image)).isEqualTo(DAMAGED);
    }

    @Test
    void givenALayeredOrAnimatedAvif_whenChecked_thenItsLargestStatedSizeCounts() {
        // given
        byte[] movie = TestImages.fixture("animated.avif");
        int entry = new String(movie, StandardCharsets.ISO_8859_1).indexOf("stsd") + 16;
        byte[] hugeMovie = movie.clone();
        System.arraycopy(new byte[] {(byte) 0xEA, 0x60, (byte) 0xEA, 0x60}, 0, hugeMovie, entry + 28, 4);

        byte[] hugeTrack = movie.clone();
        int track = new String(movie, StandardCharsets.ISO_8859_1).indexOf("tkhd");
        System.arraycopy(new byte[] {0x3E, (byte) 0x80, 0, 0, 0x3E, (byte) 0x80, 0, 0}, 0, hugeTrack, track + 80, 8);

        // when / then
        assertThat(ImagePixels.problem(hugeTrack)).as("track header").isEqualTo(TOO_LARGE);
        assertThat(ImagePixels.problem(layered(7680, 4320))).isNull();
        assertThat(ImagePixels.problem(layered(8000, 5001))).isEqualTo(TOO_LARGE);
        assertThat(ImagePixels.problem(movie)).isNull();
        assertThat(ImagePixels.problem(hugeMovie)).isEqualTo(TOO_LARGE);
    }

    @Test
    void givenAnImageWithoutAReadableSize_whenChecked_thenRefused() {
        for (byte[] image : new byte[][] {Arrays.copyOf(TestImages.png(64, 48), 20), Arrays.copyOf(TestImages.jpeg(64, 48), 8),
                Arrays.copyOf(TestImages.webpLossy(64, 48), 16)}) {
            assertThat(ImagePixels.problem(image)).isEqualTo(DAMAGED);
        }
    }

    static Stream<Named<byte[]>> shownByBrowsers() throws IOException {
        byte[] gif = real("gif");
        byte[] withoutTrailer = Arrays.copyOf(gif, gif.length - 1);
        byte[] control = {0x21, (byte) 0xF9, 4, 0, 0, 0, 0, 0};
        byte[] looping = TestImages.concat(new byte[] {0x21, (byte) 0xFF, 11}, "NETSCAPE2.0".getBytes(), new byte[] {3, 1, 0, 0, 0});
        byte[] text = TestImages.concat(new byte[] {0x21, 1, 12}, new byte[12], new byte[] {1, 'a', 0});
        byte[] photo = real("jpg");
        byte[] thumbnail = TestImages.concat(new byte[] {-1, (byte) 0xE1, 0, 33}, "Exif\0\0".getBytes(), new byte[] {-1, (byte) 0xD8}, frameHeader(40), new byte[9]);
        return Stream.of(Named.of("GIF", gif), Named.of("GIF without a trailer", withoutTrailer),
                Named.of("GIF with bytes behind the trailer", TestImages.concat(gif, "more <html>".getBytes())),
                Named.of("GIF padded with zeros instead of a trailer", TestImages.concat(withoutTrailer, new byte[20])),
                Named.of("GIF cut in its pixels", Arrays.copyOf(gif, gif.length - 5)),
                Named.of("GIF whose frames lie inside the screen", splice(TestImages.gif(7680, 4320), frameAt(7679, 4319))),
                Named.of("GIF with every extension", splice(gif, looping, control, text, control, frame(3))),
                Named.of("JPEG", photo), Named.of("JPEG with bytes behind its end", TestImages.concat(photo, frameHeader(60_000))),
                Named.of("JPEG with a thumbnail", TestImages.concat(Arrays.copyOf(photo, 2), thumbnail, Arrays.copyOfRange(photo, 2, photo.length))),
                Named.of("PNG", real("png")), Named.of("animated PNG", TestImages.animated(real("png"))),
                Named.of("WebP", TestImages.fixture("opaque.webp")), Named.of("animated WebP", TestImages.fixture("animated.webp")),
                Named.of("AVIF", TestImages.fixture("alpha.avif")), Named.of("animated AVIF", TestImages.fixture("animated.avif")));
    }

    @ParameterizedTest
    @MethodSource("shownByBrowsers")
    void givenARealFileWithHarmlessOddities_whenChecked_thenAllowed(byte[] image) {
        assertThat(ImagePixels.problem(image)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg", "gif"})
    void givenARealImage_whenDecoded_thenItIsTheSameAsBefore(String format) throws IOException {
        // given
        byte[] image = real(format);

        // when
        var decoded = ImagePixels.decode(image);

        // then
        var before = ImageIO.read(new ByteArrayInputStream(image));
        assertThat(decoded.getType()).isEqualTo(before.getType());
        assertThat(decoded.getRGB(0, 0, 64, 48, null, 0, 64)).isEqualTo(before.getRGB(0, 0, 64, 48, null, 0, 64));
        assertThat(ImagePixels.decode(TestImages.fixture("opaque.webp"))).as("no reader").isNull();
    }

    @Test
    void givenAnImageWithTooManyPixels_whenDecoded_thenRefused() {
        for (byte[] image : new byte[][] {TestImages.pngWithoutPixels(8000, 5001), TestImages.gif(1, 1, 8000, 5001)}) {
            assertThatThrownBy(() -> ImagePixels.decode(image)).isInstanceOf(BusinessRuleException.class).hasMessage(TOO_LARGE);
        }
    }

    @Test
    void givenAReaderThatNamesTooManyPixels_whenReading_thenRefusedWithoutTheHeaderCheck() {
        assertThatThrownBy(() -> ImagePixels.readWithinLimit(TestImages.pngWithoutPixels(8000, 5001)))
                .isInstanceOf(BusinessRuleException.class).hasMessage(TOO_LARGE);
    }

    @Test
    void givenBoxNamesInsideTheImageData_whenChecked_thenTheyStateNoSize() {
        // given
        byte[] noise = new byte[60];
        Arrays.fill(noise, (byte) 0x7F);
        byte[] entry = TestImages.concat("stsd".getBytes(), noise);
        byte[] size = TestImages.concat(noise, "ispe".getBytes(), noise, "tkhd".getBytes(), noise, noise);

        // when / then
        assertThat(ImagePixels.problem(TestImages.concat(TestImages.fixture("opaque.avif"), TestAvif.box("free", entry, size)))).isNull();
    }

    @ParameterizedTest
    @CsvSource({"3840, 2160", "7680, 4320", "8000, 5000", "2160, 3840"})
    void givenAScreenshotOrPhotoUpToTheLimit_whenChecked_thenAllowedInEveryFormat(int width, int height) {
        for (byte[] image : new byte[][] {TestImages.png(width, height), TestImages.jpeg(width, height), TestImages.webpExtended(width, height),
                TestImages.webpLossy(width, height), TestImages.webpLossless(width, height), TestImages.gif(width, height, width, height),
                TestAvif.with(TestAvif.picture(width, height, width, height)).build()}) {
            assertThat(ImagePixels.problem(image)).isNull();
        }
        assertThat(ImagePixels.problem(TestImages.png(8000, 5001))).isEqualTo(TOO_LARGE);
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
                assertThatCode(() -> ImagePixels.problem(cut)).as("first " + length + " bytes").doesNotThrowAnyException();
            }
            for (int round = 0; round < 200; round++) {
                byte[] changed = sample.clone();
                for (int i = 0; i < 4; i++) changed[random.nextInt(changed.length)] = (byte) random.nextInt();
                assertThatCode(() -> ImagePixels.problem(changed)).doesNotThrowAnyException();
            }
        }
        assertThat(ImagePixels.problem(null)).isNull();
        assertThat(ImagePixels.problem("%PDF-1.7".getBytes())).as("no image").isNull();
    }

    /** The GIF with blocks in place of its trailer, which moves behind them. */
    private static byte[] splice(byte[] gif, byte[]... blocks) {
        return TestImages.concat(Arrays.copyOf(gif, gif.length - 1), TestImages.concat(blocks), new byte[] {0x3B});
    }

    private static byte[] layered(int width, int height) {
        return TestAvif.with(new TestAvif.Item("av01", TestAvif.still(width, height),
                List.of(TestImages.ispe(width, height), TestAvif.configuration(), TestAvif.box("a1lx", new byte[7])))).build();
    }

    private static byte[] frame(int side) {
        byte[] gif = TestImages.gif(1, 1, side, side);
        return Arrays.copyOfRange(gif, gif.length - 15, gif.length - 1);
    }

    private static byte[] frameAt(int x, int y) {
        byte[] frame = frame(1);
        System.arraycopy(new byte[] {(byte) x, (byte) (x >> 8), (byte) y, (byte) (y >> 8)}, 0, frame, 1, 4);
        return frame;
    }

    private static byte[] longerSizeBox(int side) {
        return TestAvif.box("ispe", Arrays.copyOfRange(TestImages.ispe(side, side), 8, 20), new byte[4]);
    }

    private static byte[] frameHeader(int side) {
        byte[] jpeg = TestImages.jpeg(side, side);
        return Arrays.copyOfRange(jpeg, 8, jpeg.length);
    }

    private static byte[] animationFrame(int side) {
        byte[] animation = TestImages.webpAnimation(64, side, side, 64, 48, 0);
        return Arrays.copyOfRange(animation, 30, animation.length);
    }

    private static byte[] longSizeBox(int side) {
        byte[] box = TestImages.ispe(side, side);
        return TestImages.concat(new byte[] {0, 0, 0, 1, 'i', 's', 'p', 'e', 0, 0, 0, 0, 0, 0, 0, 28}, Arrays.copyOfRange(box, 8, 20));
    }

    private static byte[] real(String format) throws IOException {
        var out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), format, out)).isTrue();
        return out.toByteArray();
    }
}
