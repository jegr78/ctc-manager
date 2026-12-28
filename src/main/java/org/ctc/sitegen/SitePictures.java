package org.ctc.sitegen;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;

/** Copies car and track pictures from the upload directory into the site assets, small enough for a tile. */
@Slf4j
final class SitePictures {
    static final int MAX_WIDTH = 640;
    private static final long MAX_PIXELS = 40_000_000;

    private SitePictures() { }

    /**
     * Copies the picture behind an {@code /uploads/} URL and returns its path below the site root; null when
     * {@link SiteLogos#source} finds none. PNG and JPEG shrink to {@link #MAX_WIDTH}, other formats stay as they are.
     */
    static String copy(String uploadDir, String url, Path outPath) {
        Path source = SiteLogos.source(uploadDir, url);
        if (source == null) return null;
        String page = "assets/img/pictures/" + url.substring("/uploads/".length());
        try {
            Path target = outPath.resolve(page);
            Files.createDirectories(Objects.requireNonNull(target.getParent()));
            Files.write(target, shrink(Files.readAllBytes(source), url));
            return page;
        } catch (IOException e) {
            log.warn("Failed to copy picture: {}", url, e);
            return null;
        }
    }

    private static byte[] shrink(byte[] image, String url) throws IOException {
        String extension = url.substring(url.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String format = switch (extension) {
            case "png" -> "png";
            case "jpg", "jpeg" -> "jpg";
            default -> null;
        };
        if (format == null || !needsShrinking(image)) return image;
        var picture = ImageIO.read(new ByteArrayInputStream(image));
        int height = Math.max(1, Math.round((float) picture.getHeight() * MAX_WIDTH / picture.getWidth()));
        var small = new BufferedImage(MAX_WIDTH, height, format.equals("png") ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(picture, 0, 0, MAX_WIDTH, height, null);
        graphics.dispose();
        var out = new ByteArrayOutputStream();
        return ImageIO.write(small, format, out) && out.size() < image.length ? out.toByteArray() : image;
    }

    /** False for a file ImageIO cannot read and for one too large to decode. */
    private static boolean needsShrinking(byte[] image) throws IOException {
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(image))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return false;
            var reader = readers.next();
            try {
                reader.setInput(input);
                return reader.getWidth(0) > MAX_WIDTH && (long) reader.getWidth(0) * reader.getHeight(0) <= MAX_PIXELS;
            } finally {
                reader.dispose();
            }
        }
    }
}
