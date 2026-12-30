package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LogoVisibilityTest {

    @TempDir
    Path dir;

    @Test
    void givenABlackShape_whenChecking_thenItNeedsTheOutline() throws IOException {
        // given
        var logo = logo("png", graphics -> {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(200, 300, 600, 400);
            graphics.setColor(Color.RED);
            graphics.fillRect(700, 300, 100, 100);
        });

        // when / then
        assertThat(LogoVisibility.needsOutline(logo)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {DataBuffer.TYPE_BYTE, DataBuffer.TYPE_USHORT})
    void givenAShapeInTheCardColorStoredAsGreyscaleWithAlpha_whenChecking_thenItNeedsTheOutline(int type) throws IOException {
        // given
        int unit = type == DataBuffer.TYPE_BYTE ? 1 : 257;
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), true, false, Transparency.TRANSLUCENT, type);
        var raster = model.createCompatibleWritableRaster(200, 200);
        for (int y = 50; y < 150; y++) for (int x = 50; x < 150; x++) raster.setPixel(x, y, new int[] {0x17 * unit, 255 * unit});
        var file = dir.resolve("grey.png");
        ImageIO.write(new BufferedImage(model, raster, false, null), "png", file.toFile());

        // when / then
        assertThat(LogoVisibility.needsOutline(file)).isTrue();
    }

    @Test
    void givenALightShapeWithABlackContourOfItsOwn_whenChecking_thenItNeedsNone() throws IOException {
        // given
        var logo = logo("png", graphics -> {
            graphics.setColor(Color.ORANGE);
            graphics.fillOval(200, 200, 600, 600);
            graphics.setColor(Color.BLACK);
            graphics.setStroke(new BasicStroke(14));
            graphics.drawOval(200, 200, 600, 600);
        });

        // when / then
        assertThat(LogoVisibility.needsOutline(logo)).isFalse();
    }

    @Test
    void givenABlackPlateWithALightBorder_whenChecking_thenItNeedsNone() throws IOException {
        // given
        var logo = logo("png", graphics -> {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(100, 250, 800, 500);
            graphics.setColor(Color.WHITE);
            graphics.setStroke(new BasicStroke(30));
            graphics.drawRect(115, 265, 770, 470);
        });

        // when / then
        assertThat(LogoVisibility.needsOutline(logo)).isFalse();
    }

    @Test
    void givenALightPictureWithoutTransparency_whenChecking_thenItNeedsNone() throws IOException {
        // given
        var logo = logo("jpg", graphics -> {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 1000, 1000);
        });

        // when / then
        assertThat(LogoVisibility.needsOutline(logo)).isFalse();
    }

    @Test
    void givenAFileThatCannotBeRead_whenChecking_thenItKeepsTheOutline() throws IOException {
        // given
        var unreadable = Files.writeString(dir.resolve("logo.svg"), "<svg/>");
        var empty = logo("png", graphics -> { });

        // when / then
        assertThat(LogoVisibility.needsOutline(unreadable)).isTrue();
        assertThat(LogoVisibility.needsOutline(empty)).as("nothing visible at all").isTrue();
        assertThat(LogoVisibility.needsOutline(dir.resolve("missing.png"))).isTrue();
    }

    private Path logo(String format, Consumer<Graphics2D> drawing) throws IOException {
        var image = new BufferedImage(1000, 1000, "jpg".equals(format) ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        drawing.accept(graphics);
        graphics.dispose();
        var file = dir.resolve("logo." + format);
        ImageIO.write(image, format, file.toFile());
        return file;
    }
}
