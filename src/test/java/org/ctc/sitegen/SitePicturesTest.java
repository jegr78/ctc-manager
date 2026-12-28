package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;
import javax.imageio.ImageIO;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.PngConverter;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SitePicturesTest {

    private static final String PRIVATE = "Test_Private place and author";

    @TempDir Path uploads;
    @TempDir Path out;
    private static final PngConverter NONE = failing(new AssertionError("The converter is not needed"));
    private final List<Integer> sides = new ArrayList<>();
    private final SiteGeneratorService.GenerationResult run = new SiteGeneratorService.GenerationResult();

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg"})
    void givenAWidePicture_whenCopying_thenItIsSmallerInTheAssets(String format) throws IOException {
        // given
        store("cars/abc/car." + format, picture(1600, 900), format);

        // when
        var path = copy("/uploads/cars/abc/car." + format, NONE);

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/car." + format);
        var copied = ImageIO.read(out.resolve(path).toFile());
        assertThat(copied.getWidth()).isEqualTo(SitePictures.MAX_WIDTH);
        assertThat(copied.getHeight()).isEqualTo(360);
        assertThat(copied.getColorModel().hasAlpha()).as("transparent ground").isEqualTo(format.equals("png"));
    }

    static List<Named<byte[]>> picturesWithMetadata() throws IOException {
        byte[] text = PRIVATE.getBytes(StandardCharsets.ISO_8859_1);
        byte[] png = encoded(transparentPicture(), "png");
        byte[] jpeg = encoded(picture(200, 100), "jpg");
        byte[] gif = encoded(picture(200, 100), "gif");
        return List.of(Named.of("PNG text", withChunk(png, "tEXt", TestImages.concat("Comment\0".getBytes(StandardCharsets.ISO_8859_1), text))),
                Named.of("PNG XMP", withChunk(png, "iTXt", TestImages.concat("XML:com.adobe.xmp\0\0\0\0\0".getBytes(StandardCharsets.ISO_8859_1), text))),
                Named.of("PNG EXIF", withChunk(png, "eXIf", text)),
                Named.of("PNG with bytes behind its end", TestImages.concat(png, text)),
                Named.of("JPEG XMP", withSegment(jpeg, 0xE1, "http://ns.adobe.com/xap/1.0/\0" + PRIVATE)),
                Named.of("JPEG IPTC", withSegment(jpeg, 0xED, "Photoshop 3.0\0" + PRIVATE)),
                Named.of("JPEG comment", withSegment(jpeg, 0xFE, PRIVATE)),
                Named.of("GIF comment", TestImages.concat(Arrays.copyOf(gif, gif.length - 1), new byte[] {0x21, (byte) 0xFE, (byte) text.length}, text, new byte[] {0, 0x3B})));
    }

    @ParameterizedTest
    @MethodSource("picturesWithMetadata")
    void givenASmallPictureWithMetadata_whenCopyingWithoutABrowser_thenOnlyItsPixelsArePublished(byte[] image) throws IOException {
        // given
        run.setBrowserFailed();

        // when
        var path = copy(write("cars/abc/small.png", image), NONE);

        // then
        byte[] published = Files.readAllBytes(out.resolve(path));
        assertThat(new String(published, StandardCharsets.ISO_8859_1)).doesNotContain(PRIVATE);
        var before = ImageIO.read(new ByteArrayInputStream(image));
        var after = ImageIO.read(new ByteArrayInputStream(published));
        assertThat(after.getWidth()).isEqualTo(before.getWidth());
        assertThat(after.getHeight()).isEqualTo(before.getHeight());
        if (path.endsWith(".png")) assertThat(pixels(after)).as("colours and transparency").isEqualTo(pixels(before));
    }

    @Test
    void givenPngWithATransparentColour_whenCopying_thenItStaysTransparent() throws IOException {
        // given
        var opaque = new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB);
        opaque.setRGB(3, 4, 0x123456);
        byte[] image = withChunk(encoded(opaque, "png"), "tRNS", new byte[6]);

        // when
        var published = ImageIO.read(out.resolve(copy(write("cars/abc/key.png", image), NONE)).toFile());

        // then
        assertThat(published.getRGB(0, 0) >>> 24).as("black is the transparent colour").isZero();
        assertThat(published.getRGB(3, 4)).isEqualTo(0xFF123456);
    }

    @Test
    void givenPngWithAColourProfile_whenCopying_thenASmallOneKeepsItAndTheConverterAppliesThatOfAWideOne() throws IOException {
        // given
        byte[] profile = "Test\0\0profile".getBytes(StandardCharsets.ISO_8859_1);
        byte[] small = withChunk(encoded(transparentPicture(), "png"), "iCCP", profile);
        var wide = write("cars/abc/wide.png", withChunk(encoded(picture(900, 500), "png"), "iCCP", profile));

        // when
        var kept = copy(write("cars/abc/small.png", small), NONE);
        byte[] converted = Files.readAllBytes(out.resolve(copy(wide, converter(new byte[] {1}))));
        var withoutBrowser = copy(wide, failing(new ConversionUnavailableException("Test without a browser")));

        // then
        assertThat(out.resolve(kept)).hasBinaryContent(small);
        assertThat(converted).containsExactly(1);
        assertThat(ImageIO.read(out.resolve(withoutBrowser).toFile()).getWidth()).isEqualTo(SitePictures.MAX_WIDTH);
    }

    static List<Named<byte[]>> modernPicturesWithMetadata() {
        byte[] exif = {'E', 'X', 'I', 'F', 4, 0, 0, 0, 'T', 'e', 's', 't'};
        byte[] xmp = {'X', 'M', 'P', ' ', 4, 0, 0, 0, 'T', 'e', 's', 't'};
        var picture = TestAvif.picture(64, 48, 64, 48);
        return List.of(Named.of("WebP EXIF", TestImages.concat(TestImages.fixture("opaque.webp"), exif)),
                Named.of("WebP XMP", TestImages.concat(TestImages.fixture("opaque.webp"), xmp)),
                Named.of("AVIF EXIF", TestAvif.with(picture, new TestAvif.Item("Exif", new byte[8], List.of())).build()),
                Named.of("AVIF XMP", TestAvif.with(picture, new TestAvif.Item("mime", new byte[8], List.of())).build()));
    }

    @ParameterizedTest
    @MethodSource("modernPicturesWithMetadata")
    void givenAWebpOrAvifWithMetadata_whenCopying_thenTheOriginalIsNeverPublished(byte[] image) throws IOException {
        // given
        var upload = write("cars/abc/modern.webp", image);
        byte[] larger = new byte[image.length + 1];

        // when
        var converted = copy(upload, converter(larger));
        var withoutBrowser = copy(upload, failing(new ConversionUnavailableException("Test without a browser")));

        // then
        assertThat(withoutBrowser).isNull();
        assertThat(out.resolve(converted)).hasBinaryContent(larger);
    }

    @Test
    void givenAnAnimationWithMetadata_whenCopying_thenItIsLeftOut() throws IOException {
        // given
        byte[] image = TestImages.concat(TestImages.fixture("animated.webp"), "EXIF".getBytes(StandardCharsets.UTF_8), new byte[4]);

        // when / then
        assertThat(copy(write("cars/abc/moving.webp", image), converter(new byte[] {1}))).isNull();
        assertThat(sides).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg"})
    void givenATurnedPicture_whenCopying_thenASmallOneKeepsItsOrientationAndTheConverterAppliesThatOfAWideOne(String format) throws IOException {
        // given
        byte[] small = turned(encoded(picture(200, 100), format), format);
        var wide = write("cars/abc/wide." + format, turned(encoded(picture(900, 500), format), format));

        // when
        var kept = copy(write("cars/abc/small." + format, small), NONE);
        byte[] converted = Files.readAllBytes(out.resolve(copy(wide, converter(new byte[] {1}))));
        var withoutBrowser = copy(wide, failing(new ConversionUnavailableException("Test without a browser")));

        // then
        assertThat(out.resolve(kept)).hasBinaryContent(small);
        assertThat(converted).containsExactly(1);
        assertThat(withoutBrowser).as("no picture instead of one that lies on its side").isNull();
    }

    private static byte[] turned(byte[] image, String format) {
        return format.equals("jpg") ? TestImages.turned(image) : ImageMetadataTest.chunk(image, "eXIf", ImageMetadataTest.exif(6, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"opaque.webp", "opaque.avif"})
    void givenWebpOrAvif_whenCopying_thenTheConverterScalesItUnlessTheOriginalIsSmaller(String fixture) throws IOException {
        // given
        byte[] original = TestImages.fixture(fixture);
        var upload = write("cars/abc/" + fixture, original);

        // when
        var scaled = copy(upload, converter(new byte[] {1}));
        var kept = copy(upload, converter(new byte[original.length + 1]));

        // then
        assertThat(scaled).isEqualTo("assets/img/pictures/cars/abc/" + fixture + ".png");
        assertThat(out.resolve(scaled)).hasBinaryContent(new byte[] {1});
        assertThat(kept).isEqualTo("assets/img/pictures/cars/abc/" + fixture);
        assertThat(out.resolve(kept)).hasBinaryContent(original);
        assertThat(sides).containsOnly(SitePictures.MAX_WIDTH);
    }

    @Test
    void givenNoBrowser_whenCopying_thenOnlyPicturesUpToOneMegabyteStayUnscaled() throws IOException {
        // given
        byte[] small = TestImages.fixture("opaque.webp");
        var little = write("cars/abc/little.webp", small);
        var large = write("cars/abc/large.webp", Arrays.copyOf(small, SitePictures.MAX_UNSCALED_BYTES + 1));
        var broken = failing(new ConversionUnavailableException("Test without a browser"));

        // when / then
        assertThat(copy(little, broken)).endsWith("little.webp");
        assertThat(copy(large, broken)).isNull();
        assertThat(copy(write("cars/abc/moving.webp", TestImages.fixture("animated.webp")), NONE)).endsWith("moving.webp");
    }

    @Test
    void givenAnUnreadablePicture_whenCopying_thenItIsLeftOut() throws IOException {
        // given
        store("cars/abc/whole.png", picture(900, 500), "png");
        byte[] whole = Files.readAllBytes(uploads.resolve("cars/abc/whole.png"));
        var refusing = failing(new BusinessRuleException("Test damage"));

        // when / then
        for (var content : new byte[][] {"no picture".getBytes(StandardCharsets.UTF_8), new byte[0], Arrays.copyOf(whole, 60), "GIF89a".getBytes(StandardCharsets.UTF_8)}) {
            assertThat(copy(write("cars/abc/broken.png", content), refusing)).isNull();
        }
        assertThat(copy(write("cars/abc/failing.webp", TestImages.fixture("opaque.webp")),
                failing(new IllegalStateException("Test failure")))).as("no failure ends the generation").isNull();
        assertThat(out).isEmptyDirectory();
    }

    @ParameterizedTest
    @ValueSource(strings = {"screen.gif", "frame.gif", "header.png", "header.jpg", "header.webp"})
    void givenASmallFileThatClaimsAHugePicture_whenCopying_thenItIsLeftOutWithoutDecoding(String name) throws IOException {
        // given
        byte[] content = switch (name) {
            case "screen.gif" -> TestImages.gif(60_000, 60_000, 1, 1);
            case "frame.gif" -> TestImages.gif(1, 1, 60_000, 60_000);
            case "header.png" -> TestImages.pngWithoutPixels(60_000, 60_000);
            case "header.jpg" -> TestImages.jpeg(60_000, 60_000);
            default -> TestImages.webpExtended(60_000, 60_000);
        };

        // when
        var path = copy(write("cars/abc/" + name, content), converter(new byte[] {1}));

        // then
        assertThat(path).isNull();
        assertThat(sides).as("the converter never sees it").isEmpty();
        assertThat(out).isEmptyDirectory();
    }

    @Test
    void givenAWideGif_whenCopying_thenItsFirstPictureIsPublishedAsPng() throws IOException {
        // given
        store("cars/abc/car.gif", picture(900, 500), "gif");

        // when
        var path = copy("/uploads/cars/abc/car.gif", NONE);

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/car.gif.png");
        assertThat(ImageIO.read(out.resolve(path).toFile()).getWidth()).isEqualTo(SitePictures.MAX_WIDTH);
    }

    @Test
    void givenAWebpNamedPng_whenCopying_thenItsContentDecides() throws IOException {
        // given
        byte[] webp = TestImages.fixture("opaque.webp");

        // when
        var path = copy(write("cars/abc/car.png", webp), converter(new byte[webp.length + 1]));

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/car.png.webp");
    }

    @Test
    void givenAPhotoWithExif_whenCopying_thenTheConverterAppliesItsOrientation() throws IOException {
        // given
        store("cars/abc/plain.jpg", picture(900, 500), "jpg");
        byte[] turned = TestImages.turned(Files.readAllBytes(uploads.resolve("cars/abc/plain.jpg")));

        // when
        var path = copy(write("cars/abc/turned.jpg", turned), converter(new byte[] {1}));

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/turned.jpg.png");
        assertThat(sides).hasSize(1);
    }

    @Test
    void givenAPhotoWithExif_whenItsConvertedPictureIsLargerOrMissing_thenTheOriginalIsNeverPublished() throws IOException {
        // given
        store("cars/abc/plain.jpg", picture(900, 500), "jpg");
        byte[] plain = Files.readAllBytes(uploads.resolve("cars/abc/plain.jpg"));
        byte[] photo = TestImages.turned(plain);
        byte[] comment = Arrays.copyOf(new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0xFF, (byte) 0xFF}, 65_537);
        byte[] late = TestImages.concat(Arrays.copyOf(plain, 2), comment, Arrays.copyOfRange(photo, 2, photo.length));
        byte[] larger = new byte[late.length + 1];

        for (var content : List.of(photo, late)) {
            // when
            var converted = copy(write("cars/abc/photo.jpg", content), converter(larger));
            var refused = copy(write("cars/abc/refused.jpg", content), failing(new BusinessRuleException("Test damage")));

            // then
            assertThat(out.resolve(converted)).hasBinaryContent(larger);
            assertThat(refused).isNull();
        }
        for (var failure : unusableBrowser()) {
            assertThat(SitePictures.copy(uploads.toString(), write("cars/abc/unconverted.jpg", photo), out, failing(failure), new SiteGeneratorService.GenerationResult())).isNull();
        }
    }

    static List<RuntimeException> unusableBrowser() {
        return List.of(new ConversionUnavailableException("Test without a browser"), new ConversionTimeoutException("Test took too long"));
    }

    @ParameterizedTest
    @MethodSource("unusableBrowser")
    void givenAnUnusableBrowser_whenCopyingMorePictures_thenOnlyThatRunGoesOnWithoutIt(RuntimeException failure) throws IOException {
        // given
        var first = write("cars/abc/first.webp", TestImages.fixture("opaque.webp"));
        var second = write("cars/abc/second.webp", TestImages.fixture("opaque.webp"));

        // when / then
        assertThat(copy(first, failing(failure))).endsWith("first.webp");
        assertThat(copy(second, NONE)).endsWith("second.webp");
        assertThat(SitePictures.copy(uploads.toString(), second, out, converter(new byte[] {1}), new SiteGeneratorService.GenerationResult()))
                .as("another run").endsWith("second.webp.png");
    }

    @Test
    void givenARefusedPicture_whenCopyingAnother_thenTheConverterIsStillUsed() throws IOException {
        // given
        var webp = write("cars/abc/car.webp", TestImages.fixture("opaque.webp"));

        // when / then
        assertThat(copy(webp, failing(new BusinessRuleException("Test damage")))).isNull();
        assertThat(copy(webp, converter(new byte[] {1}))).endsWith("car.webp.png");
    }

    @Test
    void givenAJpegWithManyScans_whenCopying_thenItIsLeftOutAboveTheLimit() throws IOException {
        // when
        var allowed = copy(write("cars/abc/allowed.jpg", TestImages.jpegWithScans(100)), converter(new byte[] {1}));
        var refused = copy(write("cars/abc/refused.jpg", TestImages.jpegWithScans(101)), converter(new byte[] {1}));

        // then
        assertThat(allowed).endsWith("allowed.jpg.png");
        assertThat(refused).isNull();
        assertThat(sides).as("the converter never sees the refused one").hasSize(1);
    }

    @Test
    void givenAnAddressThatIsNoPath_whenCopying_thenTheGenerationGoesOn() {
        // when / then
        assertThat(copy("/uploads/cars/\0.png", NONE)).isNull();
    }

    @Test
    void givenAnAddressWithDetours_whenCopying_thenTheTargetStaysBelowThePictures() throws IOException {
        // given
        store("cars/abc/small.png", picture(200, 100), "png");
        String url = "/uploads/../" + uploads.getFileName() + "/cars/abc/small.png";

        // when / then
        assertThat(copy(url, NONE)).isEqualTo("assets/img/pictures/cars/abc/small.png");
        assertThat(SiteLogos.copy(uploads.toString(), url, out, "assets", NONE, run)).isEqualTo("assets/img/logos/cars/abc/small.png");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"/uploads/cars/missing.png", "/uploads/cars/car.html", "/uploads/../secret.png", "/uploads/races/abc/settings.png", "https://example.test/car.png"})
    void givenNoUsablePicture_whenCopying_thenNothingIsWritten(String url) throws IOException {
        // given
        store("races/abc/settings.png", picture(10, 10), "png");

        // when / then
        assertThat(copy(url, NONE)).isNull();
        assertThat(out).isEmptyDirectory();
    }

    private String copy(String url, PngConverter converter) {
        return SitePictures.copy(uploads.toString(), url, out, converter, run);
    }

    private String write(String name, byte[] content) throws IOException {
        Files.createDirectories(uploads.resolve(name).getParent());
        Files.write(uploads.resolve(name), content);
        return "/uploads/" + name;
    }

    private PngConverter converter(byte[] png) {
        return new Converter(side -> {
            sides.add(side);
            return png;
        });
    }

    private static PngConverter failing(Throwable failure) {
        return new Converter(side -> {
            if (failure instanceof Error error) throw error;
            throw (RuntimeException) failure;
        });
    }

    private record Converter(IntFunction<byte[]> result) implements PngConverter {
        @Override
        public byte[] toPng(byte[] image) { throw new UnsupportedOperationException("Pictures use reencode"); }

        @Override
        public byte[] reencode(byte[] image, int maxSide, int maxResultSide) { return result.apply(maxResultSide); }
    }

    private void store(String name, BufferedImage picture, String format) throws IOException {
        var file = uploads.resolve(name);
        Files.createDirectories(file.getParent());
        ImageIO.write(picture, format, file.toFile());
    }

    private static byte[] encoded(BufferedImage picture, String format) throws IOException {
        var content = new ByteArrayOutputStream();
        ImageIO.write(picture, format, content);
        return content.toByteArray();
    }

    /** The PNG with a chunk behind its header. */
    private static byte[] withChunk(byte[] png, String type, byte[] content) {
        return TestImages.concat(Arrays.copyOf(png, 33), TestImages.chunk(type, content), Arrays.copyOfRange(png, 33, png.length));
    }

    /** The JPEG with a segment behind its start. */
    private static byte[] withSegment(byte[] jpeg, int marker, String content) {
        byte[] text = content.getBytes(StandardCharsets.ISO_8859_1);
        return TestImages.concat(Arrays.copyOf(jpeg, 2), new byte[] {(byte) 0xFF, (byte) marker, 0, (byte) (text.length + 2)}, text,
                Arrays.copyOfRange(jpeg, 2, jpeg.length));
    }

    private static int[] pixels(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private static BufferedImage transparentPicture() {
        var picture = new BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB);
        var random = new java.util.Random(2);
        for (int x = 0; x < 200; x++) for (int y = 0; y < 100; y++) picture.setRGB(x, y, random.nextInt());
        return picture;
    }

    /** Noise, because a plain picture would not become smaller. */
    private static BufferedImage picture(int width, int height) {
        var picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var random = new java.util.Random(1);
        for (int x = 0; x < width; x++) for (int y = 0; y < height; y++) picture.setRGB(x, y, random.nextInt());
        return picture;
    }
}
