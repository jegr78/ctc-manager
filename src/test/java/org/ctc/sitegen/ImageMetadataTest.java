package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ImageMetadataTest {

    static final String PRIVATE = "Test_Private place and author";

    static List<Named<byte[][]>> picturesWithMetadata() throws IOException {
        byte[] png = encoded("png");
        byte[] jpeg = encoded("jpg");
        byte[] gif = TestImages.gif(64, 48, 64, 48, 32, 24);
        byte[] plainGif = TestImages.concat(Arrays.copyOf(gif, 19), Arrays.copyOfRange(gif, 27, gif.length));
        byte[] looping = TestImages.concat(new byte[] {0x21, (byte) 0xFF, 11}, latin("NETSCAPE2.0"), new byte[] {3, 1, 0, 0, 0});
        return List.of(
                named("PNG text", png, chunk(png, "tEXt", "Comment\0" + PRIVATE)),
                named("PNG compressed text", png, chunk(png, "zTXt", PRIVATE)),
                named("PNG XMP", png, chunk(png, "iTXt", "XML:com.adobe.xmp\0\0\0\0\0" + PRIVATE)),
                named("PNG EXIF", png, chunk(png, "eXIf", PRIVATE)),
                named("PNG time", png, chunk(png, "tIME", "1234567")),
                named("PNG with a private chunk", png, chunk(png, "teSt", PRIVATE)),
                named("PNG with bytes behind its end", png, TestImages.concat(png, latin(PRIVATE))),
                named("PNG that keeps its colour profile", chunk(png, "iCCP", "Test\0\0"), chunk(chunk(png, "iCCP", "Test\0\0"), "tEXt", PRIVATE)),
                named("JPEG XMP", jpeg, segment(jpeg, 0xE1, "http://ns.adobe.com/xap/1.0/\0" + PRIVATE)),
                named("JPEG IPTC", jpeg, segment(jpeg, 0xED, "Photoshop 3.0\0" + PRIVATE)),
                named("JPEG comment", jpeg, segment(jpeg, 0xFE, PRIVATE)),
                named("JPEG with bytes behind its end", jpeg, TestImages.concat(jpeg, latin(PRIVATE))),
                named("JPEG that keeps its colour profile", segment(jpeg, 0xE2, "ICC_PROFILE\0Test"), segment(segment(jpeg, 0xE2, "ICC_PROFILE\0Test"), 0xFE, PRIVATE)),
                named("GIF comment", plainGif, gif),
                named("GIF XMP", plainGif, blocks(plainGif, TestImages.concat(new byte[] {0x21, (byte) 0xFF, 11}, latin("XMP DataXMP"), new byte[] {4}, latin("Test"), new byte[1]))),
                named("GIF that keeps its loop", blocks(plainGif, looping), blocks(blocks(plainGif, looping), new byte[] {0x21, (byte) 0xFE, 1, 'T', 0})),
                named("GIF with bytes behind its end", plainGif, TestImages.concat(plainGif, latin(PRIVATE))));
    }

    @ParameterizedTest
    @MethodSource("picturesWithMetadata")
    void givenAPictureWithMetadata_whenRemoved_thenEverythingElseStaysByteForByte(byte[][] plainAndPrivate) {
        // when / then
        assertThat(ImageMetadata.removed(plainAndPrivate[1])).isEqualTo(plainAndPrivate[0]);
        assertThat(ImageMetadata.removed(plainAndPrivate[0])).as("a picture without metadata").isEqualTo(plainAndPrivate[0]);
    }

    @ParameterizedTest
    @ValueSource(strings = {"opaque.webp", "alpha.webp", "animated.webp", "opaque.avif", "alpha.avif", "animated.avif"})
    void givenWebpOrAvifWithoutMetadata_whenRemoved_thenItStaysAsItIs(String fixture) {
        assertThat(ImageMetadata.removed(TestImages.fixture(fixture))).isEqualTo(TestImages.fixture(fixture));
    }

    static List<Named<byte[]>> needingNewPixels() throws IOException {
        byte[] webp = TestImages.fixture("opaque.webp");
        byte[] jpeg = encoded("jpg");
        var picture = TestAvif.picture(64, 48, 64, 48);
        int scan = latin1(jpeg).indexOf("\u00FF\u00DA");
        return List.of(Named.of("WebP EXIF", TestImages.concat(webp, latin("EXIF"), new byte[4])),
                Named.of("WebP XMP", TestImages.concat(webp, latin("XMP "), new byte[4])),
                Named.of("AVIF EXIF", TestAvif.with(picture, new TestAvif.Item("Exif", new byte[8], List.of())).build()),
                Named.of("AVIF XMP", TestAvif.with(picture, new TestAvif.Item("mime", new byte[8], List.of())).build()),
                Named.of("JPEG EXIF, which can turn the picture", TestImages.turned(jpeg)),
                Named.of("JPEG with a comment between its scans", TestImages.concat(Arrays.copyOf(jpeg, scan + 30), new byte[] {-1, (byte) 0xFE, 0, 3, 'T'},
                        Arrays.copyOfRange(jpeg, scan + 30, jpeg.length))));
    }

    @ParameterizedTest
    @MethodSource("needingNewPixels")
    void givenMetadataThatCannotBeCutOut_whenRemoved_thenNull(byte[] image) {
        assertThat(ImageMetadata.removed(image)).isNull();
    }

    @Test
    void givenDamagedOrForeignData_whenRemoved_thenNullOrAPictureButNeverAnException() throws IOException {
        // given
        var random = new Random(5);
        for (byte[] sample : List.of(encoded("png"), encoded("jpg"), encoded("gif"))) {
            for (int round = 0; round < 500; round++) {
                byte[] changed = Arrays.copyOf(sample, 1 + random.nextInt(sample.length));
                changed[random.nextInt(changed.length)] = (byte) random.nextInt();

                // when / then
                org.assertj.core.api.Assertions.assertThatCode(() -> ImageMetadata.removed(changed)).doesNotThrowAnyException();
            }
        }
        assertThat(ImageMetadata.removed(new byte[0])).isNull();
        assertThat(ImageMetadata.removed(latin("<svg/>"))).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg", "gif"})
    void givenAWrittenPicture_whenRemoved_thenItShowsTheSamePixels(String format) throws IOException {
        // given
        byte[] image = encoded(format);

        // when
        var cleaned = ImageIO.read(new ByteArrayInputStream(ImageMetadata.removed(image)));

        // then
        var before = ImageIO.read(new ByteArrayInputStream(image));
        assertThat(cleaned.getRGB(0, 0, 64, 48, null, 0, 64)).isEqualTo(before.getRGB(0, 0, 64, 48, null, 0, 64));
    }

    static byte[] chunk(byte[] png, String type, String content) {
        return TestImages.concat(Arrays.copyOf(png, 33), TestImages.chunk(type, latin(content)), Arrays.copyOfRange(png, 33, png.length));
    }

    /** The JPEG with a segment behind its first one. */
    static byte[] segment(byte[] jpeg, int marker, String content) {
        byte[] text = latin(content);
        return TestImages.concat(Arrays.copyOf(jpeg, 20), new byte[] {(byte) 0xFF, (byte) marker, 0, (byte) (text.length + 2)}, text,
                Arrays.copyOfRange(jpeg, 20, jpeg.length));
    }

    /** The GIF with a block behind its colour table of two entries. */
    private static byte[] blocks(byte[] gif, byte[] block) {
        return TestImages.concat(Arrays.copyOf(gif, 19), block, Arrays.copyOfRange(gif, 19, gif.length));
    }

    private static Named<byte[][]> named(String name, byte[] plain, byte[] withMetadata) {
        return Named.of(name, new byte[][] {plain, withMetadata});
    }

    private static byte[] latin(String text) { return text.getBytes(StandardCharsets.ISO_8859_1); }

    private static String latin1(byte[] data) { return new String(data, StandardCharsets.ISO_8859_1); }

    static byte[] encoded(String format) throws IOException {
        var picture = new BufferedImage(64, 48, format.equals("png") ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var random = new Random(3);
        for (int x = 0; x < 64; x++) for (int y = 0; y < 48; y++) picture.setRGB(x, y, random.nextInt());
        var out = new ByteArrayOutputStream();
        ImageIO.write(picture, format, out);
        return out.toByteArray();
    }
}
