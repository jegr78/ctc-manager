package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SitePicturesTest {

    @TempDir Path uploads;
    @TempDir Path out;

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpg"})
    void givenAWidePicture_whenCopying_thenItIsSmallerInTheAssets(String format) throws IOException {
        // given
        store("cars/abc/car." + format, picture(1600, 900), format);

        // when
        var path = SitePictures.copy(uploads.toString(), "/uploads/cars/abc/car." + format, out);

        // then
        assertThat(path).isEqualTo("assets/img/pictures/cars/abc/car." + format);
        var copied = ImageIO.read(out.resolve(path).toFile());
        assertThat(copied.getWidth()).isEqualTo(SitePictures.MAX_WIDTH);
        assertThat(copied.getHeight()).isEqualTo(360);
        assertThat(copied.getColorModel().hasAlpha()).as("transparent ground").isEqualTo(format.equals("png"));
    }

    @Test
    void givenASmallPictureOrAnotherFormat_whenCopying_thenItStaysAsItIs() throws IOException {
        // given
        store("cars/abc/small.png", picture(200, 100), "png");
        Files.write(uploads.resolve("cars/abc/car.webp"), TestImages.fixture("opaque.webp"));
        Files.writeString(uploads.resolve("cars/abc/broken.png"), "no picture");

        for (var name : new String[] {"small.png", "car.webp", "broken.png"}) {
            // when
            var path = SitePictures.copy(uploads.toString(), "/uploads/cars/abc/" + name, out);

            // then
            assertThat(out.resolve(path)).hasSameBinaryContentAs(uploads.resolve("cars/abc/" + name));
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"/uploads/cars/missing.png", "/uploads/cars/car.html", "/uploads/../secret.png", "/uploads/races/abc/settings.png", "https://example.test/car.png"})
    void givenNoUsablePicture_whenCopying_thenNothingIsWritten(String url) throws IOException {
        // given
        store("races/abc/settings.png", picture(10, 10), "png");

        // when / then
        assertThat(SitePictures.copy(uploads.toString(), url, out)).isNull();
        assertThat(out).isEmptyDirectory();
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
