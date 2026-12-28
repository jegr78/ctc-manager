package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ImageMetadataTest {

    static final String PRIVATE = "Test_Private place and author";
    /** States that the three colours are red, green and blue. */
    private static final String ADOBE = "Adobe\0d\0\0\0\0\0";
    private static final byte[] TABLE = {-1, (byte) 0xDB, 0, 6, -1, (byte) 0xD9, -1, (byte) 0xFE};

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
                named("PNG that keeps its HDR values", chunk(chunk(png, "mDCV", "Test"), "cLLI", "Test"), chunk(chunk(chunk(png, "mDCV", "Test"), "cLLI", "Test"), "tEXt", PRIVATE)),
                named("PNG that keeps only its orientation", chunk(png, "eXIf", exif(6, "")), chunk(png, "eXIf", exif(6, PRIVATE))),
                named("PNG with a normal orientation", png, chunk(png, "eXIf", exif(1, PRIVATE))),
                named("PNG time", png, chunk(png, "tIME", "1234567")),
                named("PNG with a private chunk", png, chunk(png, "teSt", PRIVATE)),
                named("PNG with bytes behind its end", png, TestImages.concat(png, latin(PRIVATE))),
                named("PNG that keeps its colour profile", chunk(png, "iCCP", "Test\0\0"), chunk(chunk(png, "iCCP", "Test\0\0"), "tEXt", PRIVATE)),
                named("JPEG XMP", jpeg, segment(jpeg, 0xE1, "http://ns.adobe.com/xap/1.0/\0" + PRIVATE)),
                named("JPEG IPTC", jpeg, segment(jpeg, 0xED, "Photoshop 3.0\0" + PRIVATE)),
                named("JPEG comment", jpeg, segment(jpeg, 0xFE, PRIVATE)),
                named("JPEG that keeps only its orientation", TestImages.turned(jpeg), exifSegment(jpeg, 6, PRIVATE)),
                named("JPEG with a normal orientation", jpeg, exifSegment(jpeg, 1, PRIVATE)),
                named("JPEG with damaged EXIF data", jpeg, segment(jpeg, 0xE1, "Exif\0\0MM")),
                named("JPEG with an orientation of another type", jpeg, segment(jpeg, 0xE1, "Exif\0\0" + exif(6, PRIVATE).replace('\u0003', '\u0004'))),
                named("JPEG with a thumbnail", jpeg, withThumbnail(jpeg)),
                named("JPEG with a second thumbnail", jpeg, segment(jpeg, 0xE0, "JFXX\0" + PRIVATE)),
                named("JPEG with camera data", jpeg, segment(jpeg, 0xE0, "II*\0HEAPCCDR" + PRIVATE)),
                named("JPEG that keeps its Adobe marker", segment(jpeg, 0xEE, ADOBE), segment(jpeg, 0xEE, ADOBE + PRIVATE)),
                named("JPEG with another marker 14", jpeg, segment(jpeg, 0xEE, PRIVATE)),
                named("JPEG with several pictures", jpeg, segment(jpeg, 0xE2, "MPF\0" + PRIVATE)),
                named("JPEG with a reserved marker", jpeg, segment(jpeg, 0xF5, PRIVATE)),
                named("JPEG with fill bytes", jpeg, withFillBytes(segment(jpeg, 0xE1, PRIVATE))),
                named("JPEG with a comment between its scans", scans(new byte[0]), scans(new byte[] {-1, (byte) 0xFE, 0, 6, 'T', 'e', 's', 't'})),
                named("JPEG with an end marker inside a table", scans(TABLE), scans(TABLE)),
                named("JPEG with several profile parts", segment(segment(jpeg, 0xE2, "ICC_PROFILE\0Tes2"), 0xE2, "ICC_PROFILE\0Tes1"),
                        segment(segment(segment(jpeg, 0xE2, "ICC_PROFILE\0Tes2"), 0xFE, PRIVATE), 0xE2, "ICC_PROFILE\0Tes1")),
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
    @ValueSource(strings = {"opaque.webp", "alpha.webp", "animated.webp", "opaque.avif", "alpha.avif", "avif/apple-alpha.avif", "avif/libaom-grid.avif"})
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
                Named.of("WebP with an unknown chunk", riff(webp, latin("C2PA"), new byte[] {4, 0, 0, 0}, latin("Test"))),
                Named.of("WebP with bytes behind its end", TestImages.concat(webp, latin(PRIVATE))),
                Named.of("AVIF with an unknown box behind its pictures", TestImages.concat(TestImages.fixture("opaque.avif"), TestAvif.box("test", latin(PRIVATE)))),
                Named.of("AVIF with bytes behind its end", TestImages.concat(TestImages.fixture("opaque.avif"), latin(PRIVATE))),
                Named.of("AVIF with an unknown box before its pictures", TestAvif.with(picture).beforeMeta(TestAvif.box("test")).build()),
                Named.of("AVIF with free space in its description", avifWithFreeSpace(picture)),
                Named.of("JPEG with a fill byte inside a scan", scans(new byte[] {-1, -1, 0, 0, 4, 'T', 'e'})),
                Named.of("JPEG with a second start", scans(new byte[] {-1, (byte) 0xD8, 0, 4, 'T', 'e'})),
                Named.of("JPEG with a marker that has no length", scans(new byte[] {-1, 1, 0, 4, 'T', 'e'})),
                Named.of("animated AVIF, which states its time", TestImages.fixture("animated.avif")),
                Named.of("JPEG with a comment inside a scan", TestImages.concat(Arrays.copyOf(jpeg, scan + 30), new byte[] {-1, (byte) 0xFE, 0, 3, 'T'},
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
                assertThatCode(() -> ImageMetadata.removed(changed)).doesNotThrowAnyException();
            }
        }
        assertThat(ImageMetadata.removed(new byte[0])).isNull();
        assertThat(ImageMetadata.removed(latin("<svg/>"))).isNull();
    }

    static List<Named<byte[]>> decodable() throws IOException {
        byte[] jpeg = encoded("jpg");
        return List.of(Named.of("PNG", chunk(encoded("png"), "tEXt", PRIVATE)), Named.of("JPEG", segment(jpeg, 0xFE, PRIVATE)),
                Named.of("progressive JPEG", segment(progressive(), 0xFE, PRIVATE)),
                Named.of("GIF", TestImages.concat(encoded("gif"), latin(PRIVATE))));
    }

    @ParameterizedTest
    @MethodSource("decodable")
    void givenAPictureWithMetadata_whenRemoved_thenItShowsTheSamePixels(byte[] image) throws IOException {
        // when
        byte[] cleaned = ImageMetadata.removed(image);

        // then
        assertThat(latin1(cleaned)).doesNotContain(PRIVATE);
        assertThat(pixels(cleaned)).isEqualTo(pixels(image));
    }

    @Test
    void givenAPrintJpegWithAnAdobeMarker_whenRemoved_thenItsFourColoursStayTheSame() throws IOException {
        // given
        var raster = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, 64, 48, 4, null);
        var random = new Random(4);
        for (int x = 0; x < 64; x++) for (int y = 0; y < 48; y++) for (int band = 0; band < 4; band++) raster.setSample(x, y, band, random.nextInt(256));
        byte[] jpeg = written(new IIOImage(raster, null, null), ImageWriteParam.MODE_DISABLED);
        byte[] adobe = latin(ADOBE.substring(0, 11) + "\u0002" + PRIVATE);
        byte[] image = TestImages.concat(Arrays.copyOf(jpeg, 2), new byte[] {-1, (byte) 0xEE, 0, (byte) (adobe.length + 2)}, adobe, Arrays.copyOfRange(jpeg, 2, jpeg.length));

        // when
        byte[] cleaned = ImageMetadata.removed(image);

        // then
        assertThat(latin1(cleaned)).doesNotContain(PRIVATE);
        assertThat(samples(cleaned)).isEqualTo(samples(image));
        assertThat(latin1(cleaned)).as("browsers read the kind of colours from the marker").contains("Adobe");
    }

    private static int[] samples(byte[] jpeg) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName("jpg").next();
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(jpeg))) {
            reader.setInput(input);
            return reader.readRaster(0, null).getPixels(0, 0, 64, 48, (int[]) null);
        } finally {
            reader.dispose();
        }
    }

    /** EXIF data with the orientation as its only entry and other bytes behind it. */
    static String exif(int orientation, String rest) {
        return "MM\0*\0\0\0\u0008\0\u0001\u0001\u0012\0\u0003\0\0\0\u0001\0" + (char) orientation + "\0\0\0\0\0\0" + rest;
    }

    static byte[] exifSegment(byte[] jpeg, int orientation, String rest) {
        byte[] content = latin("Exif\0\0" + exif(orientation, rest));
        return TestImages.concat(Arrays.copyOf(jpeg, 2), new byte[] {-1, (byte) 0xE1, 0, (byte) (content.length + 2)}, content, Arrays.copyOfRange(jpeg, 2, jpeg.length));
    }

    /** The JPEG with a thumbnail of one pixel in its first segment. */
    private static byte[] withThumbnail(byte[] jpeg) {
        byte[] first = Arrays.copyOf(jpeg, 20);
        first[5] = 19;
        first[18] = 1;
        first[19] = 1;
        return TestImages.concat(first, new byte[] {1, 2, 3}, Arrays.copyOfRange(jpeg, 20, jpeg.length));
    }

    private static byte[] withFillBytes(byte[] jpeg) {
        return TestImages.concat(Arrays.copyOf(jpeg, 20), new byte[] {-1, -1}, Arrays.copyOfRange(jpeg, 20, jpeg.length));
    }

    /** Two scans with a segment between them. */
    private static byte[] scans(byte[] between) {
        byte[] jpeg = TestImages.jpegWithScans(2);
        int second = latin1(jpeg).lastIndexOf("\u00FF\u00DA");
        return TestImages.concat(Arrays.copyOf(jpeg, second), between, Arrays.copyOfRange(jpeg, second, jpeg.length));
    }

    private static byte[] avifWithFreeSpace(TestAvif.Item picture) {
        var properties = new ArrayList<>(picture.properties());
        properties.add(TestAvif.box("free", latin(PRIVATE)));
        return TestAvif.with(new TestAvif.Item(picture.type(), picture.data(), properties)).build();
    }

    /** The WebP with a part that its header counts. */
    private static byte[] riff(byte[] webp, byte[]... part) {
        byte[] image = TestImages.concat(webp, TestImages.concat(part));
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(4, image.length - 8);
        return image;
    }

    private static byte[] progressive() throws IOException {
        return written(new IIOImage(ImageIO.read(new ByteArrayInputStream(encoded("jpg"))), null, null), ImageWriteParam.MODE_DEFAULT);
    }

    private static byte[] written(IIOImage image, int progressiveMode) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("jpg").next();
        var settings = writer.getDefaultWriteParam();
        settings.setProgressiveMode(progressiveMode);
        var out = new ByteArrayOutputStream();
        try (var output = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(output);
            writer.write(null, image, settings);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static int[] pixels(byte[] image) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(image)).getRGB(0, 0, 64, 48, null, 0, 64);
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
