package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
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
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.PngConverter;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SitePicturesTest {

    @TempDir Path uploads;
    @TempDir Path out;
    private static final PngConverter NONE = failing(new AssertionError("The converter is not needed"));
    private final List<Integer> sides = new ArrayList<>();

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg"})
    void givenAWidePicture_whenCopying_thenItIsSmallerInTheAssets(String format) throws IOException {
        // given
        store("cars/abc/car." + format, picture(1600, 900), format);

        // when
        var path = SitePictures.copy(uploads.toString(), "/uploads/cars/abc/car." + format, out, NONE);

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/car." + format);
        var copied = ImageIO.read(out.resolve(path).toFile());
        assertThat(copied.getWidth()).isEqualTo(SitePictures.MAX_WIDTH);
        assertThat(copied.getHeight()).isEqualTo(360);
        assertThat(copied.getColorModel().hasAlpha()).as("transparent ground").isEqualTo(format.equals("png"));
    }

    @Test
    void givenASmallPicture_whenCopying_thenItStaysAsItIs() throws IOException {
        // given
        store("cars/abc/small.png", picture(200, 100), "png");

        // when
        var path = SitePictures.copy(uploads.toString(), "/uploads/cars/abc/small.png", out, NONE);

        // then
        assertThat(out.resolve(path)).hasSameBinaryContentAs(uploads.resolve("cars/abc/small.png"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"opaque.webp", "opaque.avif"})
    void givenWebpOrAvif_whenCopying_thenTheConverterScalesItUnlessTheOriginalIsSmaller(String fixture) throws IOException {
        // given
        byte[] original = TestImages.fixture(fixture);
        var upload = write("cars/abc/" + fixture, original);

        // when
        var scaled = SitePictures.copy(uploads.toString(), upload, out, converter(new byte[] {1}));
        var kept = SitePictures.copy(uploads.toString(), upload, out, converter(new byte[original.length + 1]));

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
        assertThat(SitePictures.copy(uploads.toString(), little, out, broken)).endsWith("little.webp");
        assertThat(SitePictures.copy(uploads.toString(), large, out, broken)).isNull();
        assertThat(SitePictures.copy(uploads.toString(), write("cars/abc/moving.webp", TestImages.fixture("animated.webp")), out, NONE)).endsWith("moving.webp");
    }

    @Test
    void givenAnUnreadablePicture_whenCopying_thenItIsLeftOut() throws IOException {
        // given
        store("cars/abc/whole.png", picture(900, 500), "png");
        byte[] whole = Files.readAllBytes(uploads.resolve("cars/abc/whole.png"));
        var refusing = failing(new BusinessRuleException("Test damage"));

        // when / then
        for (var content : new byte[][] {"no picture".getBytes(StandardCharsets.UTF_8), new byte[0], Arrays.copyOf(whole, 60), "GIF89a".getBytes(StandardCharsets.UTF_8)}) {
            assertThat(SitePictures.copy(uploads.toString(), write("cars/abc/broken.png", content), out, refusing)).isNull();
        }
        assertThat(SitePictures.copy(uploads.toString(), write("cars/abc/failing.webp", TestImages.fixture("opaque.webp")), out,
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
            case "header.png" -> TestImages.pngClaiming(60_000, 60_000);
            case "header.jpg" -> TestImages.jpeg(60_000, 60_000);
            default -> TestImages.webpExtended(60_000, 60_000);
        };

        // when
        var path = SitePictures.copy(uploads.toString(), write("cars/abc/" + name, content), out, converter(new byte[] {1}));

        // then
        assertThat(path).isNull();
        assertThat(sides).as("the converter never sees it").isEmpty();
        assertThat(out).isEmptyDirectory();
    }

    @Test
    void givenAGif_whenCopying_thenItsHeaderSufficesAndOneMegabyteIsTheLimit() throws IOException {
        // given
        byte[] gif = TestImages.gif(64, 48, 64, 48);

        // when / then
        assertThat(SitePictures.copy(uploads.toString(), write("cars/abc/car.gif", gif), out, NONE)).isEqualTo("assets/img/pictures/cars/abc/car.gif");
        assertThat(SitePictures.copy(uploads.toString(), write("cars/abc/large.gif", Arrays.copyOf(gif, SitePictures.MAX_UNSCALED_BYTES + 1)), out, NONE)).isNull();
    }

    @Test
    void givenAWebpNamedPng_whenCopying_thenItsContentDecides() throws IOException {
        // given
        byte[] webp = TestImages.fixture("opaque.webp");

        // when
        var path = SitePictures.copy(uploads.toString(), write("cars/abc/car.png", webp), out, converter(new byte[webp.length + 1]));

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/car.png.webp");
    }

    @Test
    void givenAPhotoWithExif_whenCopying_thenTheConverterAppliesItsOrientation() throws IOException {
        // given
        store("cars/abc/plain.jpg", picture(900, 500), "jpg");
        byte[] turned = TestImages.turned(Files.readAllBytes(uploads.resolve("cars/abc/plain.jpg")));

        // when
        var path = SitePictures.copy(uploads.toString(), write("cars/abc/turned.jpg", turned), out, converter(new byte[] {1}));

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/turned.jpg.png");
        assertThat(sides).hasSize(1);
    }

    @Test
    void givenAnAddressWithDetours_whenCopying_thenTheTargetStaysBelowThePictures() throws IOException {
        // given
        store("cars/abc/small.png", picture(200, 100), "png");
        String url = "/uploads/../" + uploads.getFileName() + "/cars/abc/small.png";

        // when / then
        assertThat(SitePictures.copy(uploads.toString(), url, out, NONE)).isEqualTo("assets/img/pictures/cars/abc/small.png");
        assertThat(SiteLogos.copy(uploads.toString(), url, out, "assets")).isEqualTo("assets/img/logos/cars/abc/small.png");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"/uploads/cars/missing.png", "/uploads/cars/car.html", "/uploads/../secret.png", "/uploads/races/abc/settings.png", "https://example.test/car.png"})
    void givenNoUsablePicture_whenCopying_thenNothingIsWritten(String url) throws IOException {
        // given
        store("races/abc/settings.png", picture(10, 10), "png");

        // when / then
        assertThat(SitePictures.copy(uploads.toString(), url, out, NONE)).isNull();
        assertThat(out).isEmptyDirectory();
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

    /** Noise, because a plain picture would not become smaller. */
    private static BufferedImage picture(int width, int height) {
        var picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var random = new java.util.Random(1);
        for (int x = 0; x < width; x++) for (int y = 0; y < height; y++) picture.setRGB(x, y, random.nextInt());
        return picture;
    }
}
