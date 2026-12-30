package org.ctc.sitegen;

import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.ImagePixels;
import org.ctc.sitegen.model.TeamColor;

/** Decides which logos would vanish on the dark cards of the site without a light outline. */
@Slf4j
final class LogoVisibility {
    /** The size of a logo beside a team name, the smallest on the site. */
    private static final int WIDTH = 44;
    private static final int HEIGHT = 34;
    /** A dark contour is harmless when something visible lies this many pixels beside it. */
    private static final int REACH = 2;
    /** The share of the edge that may be lost in the background. */
    private static final double LOST_EDGE = 0.38;
    private static final int OPAQUE = 128;

    private LogoVisibility() { }

    /** True for a logo whose edge is mostly lost in the background, and for one that cannot be read. */
    static boolean needsOutline(Path logo) {
        try {
            byte[] data = Files.readAllBytes(logo);
            if (ImageContent.jpegScans(data) > ImageContent.MAX_JPEG_SCANS) return true;
            var image = ImagePixels.decode(data);
            if (image == null) return true;
            if (image.getRaster().getNumBands() == 2) image = greyAsStored(image);
            while (Math.max(image.getWidth(), image.getHeight()) > 1024) image = scaled(image, half(image.getWidth()), half(image.getHeight()));
            var shape = shape(image);
            return shape == null || lostEdge(small(image.getSubimage(shape.x, shape.y, shape.width, shape.height))) >= LOST_EDGE;
        } catch (IOException | RuntimeException unreadable) {
            log.debug("A logo cannot be read and keeps its outline", unreadable);
            return true;
        }
    }

    /** Java brightens greyscale with alpha while drawing it, browsers show the stored values. */
    private static BufferedImage greyAsStored(BufferedImage image) {
        var raster = image.getRaster();
        int shift = raster.getSampleModel().getSampleSize(0) - 8;
        var result = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var pixel = new int[2];
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                raster.getPixel(x, y, pixel);
                result.setRGB(x, y, (pixel[1] >> shift) << 24 | (pixel[0] >> shift) * 0x010101);
            }
        }
        return result;
    }

    private static Rectangle shape(BufferedImage image) {
        Rectangle shape = null;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (!opaque(image, x, y)) continue;
                if (shape == null) shape = new Rectangle(x, y, 1, 1);
                else shape.add(new Rectangle(x, y, 1, 1));
            }
        }
        return shape;
    }

    private static BufferedImage small(BufferedImage logo) {
        double scale = Math.min((double) WIDTH / logo.getWidth(), (double) HEIGHT / logo.getHeight());
        int width = Math.max(1, (int) Math.round(logo.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(logo.getHeight() * scale));
        var image = logo;
        // Halving keeps thin lines that one large step would skip.
        while (image.getWidth() > 2 * width) image = scaled(image, half(image.getWidth()), half(image.getHeight()));
        return scaled(image, width, height);
    }

    private static double lostEdge(BufferedImage logo) {
        int edge = 0;
        int lost = 0;
        for (int y = 0; y < logo.getHeight(); y++) {
            for (int x = 0; x < logo.getWidth(); x++) {
                if (!opaque(logo, x, y) || opaque(logo, x - 1, y) && opaque(logo, x + 1, y) && opaque(logo, x, y - 1) && opaque(logo, x, y + 1)) continue;
                edge++;
                if (!visibleNear(logo, x, y)) lost++;
            }
        }
        return edge == 0 ? 1 : (double) lost / edge;
    }

    private static boolean visibleNear(BufferedImage logo, int x, int y) {
        for (int row = Math.max(0, y - REACH); row <= Math.min(logo.getHeight() - 1, y + REACH); row++) {
            for (int column = Math.max(0, x - REACH); column <= Math.min(logo.getWidth() - 1, x + REACH); column++) {
                int pixel = logo.getRGB(column, row);
                if (TeamColor.standsOut(pixel, (pixel >>> 24) / 255.0)) return true;
            }
        }
        return false;
    }

    private static boolean opaque(BufferedImage image, int x, int y) {
        return x >= 0 && y >= 0 && x < image.getWidth() && y < image.getHeight() && image.getRGB(x, y) >>> 24 >= OPAQUE;
    }

    private static int half(int side) { return Math.max(1, side / 2); }

    private static BufferedImage scaled(BufferedImage image, int width, int height) {
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = result.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(image, 0, 0, width, height, null);
        graphics.dispose();
        return result;
    }
}
