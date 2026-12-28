package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.PngConverter;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SiteLogosTest {

    @TempDir Path uploads;
    @TempDir Path out;
    private static final PngConverter NONE = converter((image, side) -> {
        throw new AssertionError("The converter is not needed");
    });
    private final SiteGeneratorService.GenerationResult run = new SiteGeneratorService.GenerationResult();

    @Test
    void givenImageLogo_whenCopying_thenItLandsInTheAssets() throws Exception {
        // given
        Files.createDirectories(uploads.resolve("teams/abc"));
        Files.writeString(uploads.resolve("teams/abc/logo.PNG"), "png");

        // when
        var path = SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/logo.PNG", out, "../assets", NONE, run);

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo.PNG");
        assertThat(out.resolve("assets/img/logos/teams/abc/logo.PNG")).exists();
    }

    @Test
    void givenAvifLogo_whenCopying_thenItLandsInTheAssets() throws Exception {
        // given
        byte[] avif = TestImages.fixture("opaque.avif");
        Files.write(Files.createDirectories(uploads.resolve("teams/abc")).resolve("logo.avif"), avif);

        // when
        var path = SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/logo.avif", out, "../assets", NONE, run);

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo.avif");
        assertThat(out.resolve("assets/img/logos/teams/abc/logo.avif")).hasBinaryContent(avif);
    }

    @Test
    void givenUploadWithoutImageExtension_whenCopying_thenSkipIt() throws Exception {
        // given
        Files.createDirectories(uploads.resolve("teams/abc"));
        Files.writeString(uploads.resolve("teams/abc/logo.html"), "<script></script>");

        // when
        var path = SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/logo.html", out, "../assets", NONE, run);

        // then
        assertThat(path).as("the publication rejects non-image files").isNull();
        assertThat(out.resolve("assets")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg", "gif"})
    void givenALogoWithMetadata_whenCopying_thenOnlyTheMetadataIsGoneAndTheAddressStays(String format) throws IOException {
        // given
        byte[] plain = ImageMetadataTest.encoded(format);
        byte[] logo = switch (format) {
            case "png" -> ImageMetadataTest.chunk(plain, "tEXt", ImageMetadataTest.PRIVATE);
            case "jpg" -> ImageMetadataTest.segment(plain, 0xE1, "http://ns.adobe.com/xap/1.0/\0" + ImageMetadataTest.PRIVATE);
            default -> TestImages.concat(plain, ImageMetadataTest.PRIVATE.getBytes(StandardCharsets.UTF_8));
        };

        // when
        var path = copy("logo." + format, logo, NONE);

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo." + format);
        assertThat(published(path)).isEqualTo(plain);
        assertThat(run.getWarnings()).isEmpty();
    }

    @Test
    void givenALogoThatNeedsNewPixels_whenCopying_thenTheConverterDrawsItInFullSizeAndTheAddressNamesItsFormat() throws IOException {
        // given
        byte[] photo = TestImages.turned(ImageMetadataTest.encoded("jpg"));
        var sides = new ArrayList<Integer>();

        // when
        var path = copy("logo.jpg", photo, converter((image, side) -> {
            sides.add(side);
            return new byte[] {1};
        }));

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo.jpg.png");
        assertThat(published(path)).containsExactly(1);
        assertThat(sides).as("no scaling").containsExactly(SitePictures.MAX_SIDE);
        assertThat(run.getWarnings()).isEmpty();
    }

    static List<Named<byte[]>> uncleanable() throws IOException {
        return List.of(Named.of("no browser", TestImages.turned(ImageMetadataTest.encoded("jpg"))),
                Named.of("animation", TestImages.concat(TestImages.fixture("animated.webp"), "EXIF".getBytes(StandardCharsets.UTF_8), new byte[4])),
                Named.of("damaged file", Arrays.copyOf(ImageMetadataTest.encoded("png"), 60)),
                Named.of("SVG", "<svg/>".getBytes(StandardCharsets.UTF_8)));
    }

    @ParameterizedTest
    @MethodSource("uncleanable")
    void givenALogoThatCannotBeCleaned_whenCopying_thenItStaysOnTheSiteWithAWarning(byte[] logo) throws IOException {
        // when
        var path = copy("logo.svg", logo, converter((image, side) -> {
            throw new ConversionUnavailableException("Test without a browser");
        }));

        // then
        assertThat(path).isEqualTo("../assets/img/logos/teams/abc/logo.svg");
        assertThat(published(path)).isEqualTo(logo);
        assertThat(run.getWarnings()).singleElement().asString().startsWith("The logo teams/abc/logo.svg is on the site as it was uploaded");
    }

    @Test
    void givenAConvertedLogoThatIsTooLargeToPublish_whenCopying_thenTheOriginalStaysWithAWarning() throws IOException {
        // given
        byte[] photo = TestImages.turned(ImageMetadataTest.encoded("jpg"));

        // when
        var path = copy("logo.jpg", photo, converter((image, side) -> new byte[SiteLogos.MAX_CONVERTED_BYTES + 1]));

        // then
        assertThat(published(path)).isEqualTo(photo);
        assertThat(run.getWarnings()).hasSize(1);
    }

    @Test
    void givenAnAddressThatIsNoPath_whenCopying_thenTheGenerationGoesOn() {
        assertThat(SiteLogos.copy(uploads.toString(), "/uploads/teams/\0.png", out, "../assets", NONE, run)).isNull();
    }

    private String copy(String name, byte[] logo, PngConverter converter) throws IOException {
        Files.write(Files.createDirectories(uploads.resolve("teams/abc")).resolve(name), logo);
        return SiteLogos.copy(uploads.toString(), "/uploads/teams/abc/" + name, out, "../assets", converter, run);
    }

    private byte[] published(String path) throws IOException {
        return Files.readAllBytes(out.resolve(path.substring("../".length())));
    }

    private static PngConverter converter(BiFunction<byte[], Integer, byte[]> reencode) {
        return new PngConverter() {
            @Override
            public byte[] toPng(byte[] image) { throw new UnsupportedOperationException("Logos use reencode"); }

            @Override
            public byte[] reencode(byte[] image, int maxSide, int maxResultSide) { return reencode.apply(image, maxResultSide); }
        };
    }
}
