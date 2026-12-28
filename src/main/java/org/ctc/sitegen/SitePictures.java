package org.ctc.sitegen;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.PngConverter;

/** Copies car and track pictures from the upload directory into the site assets, small enough for a tile. */
@Slf4j
final class SitePictures {
    static final int MAX_WIDTH = 640;
    /** A picture that cannot be scaled is copied up to this size. */
    static final int MAX_UNSCALED_BYTES = 1_000_000;
    private static final long MAX_PIXELS = 40_000_000;
    private static final int MAX_SIDE = 16_384;

    private SitePictures() { }

    /** A picture as it goes to the site, with the extension that names its real format. */
    private record Picture(byte[] content, String extension) { }

    /**
     * Copies the picture behind an {@code /uploads/} URL at most {@link #MAX_WIDTH} wide and returns its path below the
     * site root; null when {@link SiteLogos#source} finds none, or when it is unreadable or can be neither scaled nor
     * copied as it is. Once the browser of the converter fails, the rest of the {@code run} goes on without it.
     */
    static String copy(String uploadDir, String url, Path outPath, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        try {
            Path source = SiteLogos.source(uploadDir, url);
            if (source == null) return null;
            var picture = prepared(Files.readAllBytes(source), converter, run);
            if (picture == null) {
                log.warn("Leaving out a picture that is unreadable or cannot be scaled: {}", url);
                return null;
            }
            String stored = SiteLogos.below(uploadDir, source);
            String page = "assets/img/pictures/" + (ofFormat(stored, picture.extension()) ? stored : stored + picture.extension());
            Path target = outPath.resolve(page);
            Files.createDirectories(Objects.requireNonNull(target.getParent()));
            Files.write(target, picture.content());
            return page;
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to copy picture: {}", url, e);
            return null;
        }
    }

    private static boolean ofFormat(String name, String extension) {
        try {
            return ImageContent.Format.ofFilename(name).extension().equals(extension);
        } catch (IllegalArgumentException other) {
            return name.toLowerCase(java.util.Locale.ROOT).endsWith(extension);
        }
    }

    private static Picture prepared(byte[] image, PngConverter converter, SiteGeneratorService.GenerationResult run) throws IOException {
        if (ImageContent.jpegScans(image) > ImageContent.MAX_JPEG_SCANS) return null;
        boolean gif = ImageContent.isGif(image);
        var format = ImageContent.detect(image);
        if (format == null && !gif || gif && image.length > MAX_UNSCALED_BYTES || pixels(image, format) > MAX_PIXELS) return null;
        if (gif) return unscaled(image, ".gif");
        if (ImageContent.isAnimated(image)) return unscaled(image, format.extension());
        // Only the converter applies the orientation of a photo, whose original may state where it was taken.
        boolean photo = format == ImageContent.Format.JPEG && hasExif(image);
        if (format == ImageContent.Format.PNG || format == ImageContent.Format.JPEG && !photo) {
            try {
                return new Picture(shrink(image, format), format.extension());
            } catch (IOException | RuntimeException unreadable) {
                log.debug("ImageIO cannot read a {} picture, trying the converter", format, unreadable);
            }
        }
        var original = photo ? null : unscaled(image, format.extension());
        if (run.isBrowserFailed()) return original;
        try {
            byte[] png = converter.reencode(image, MAX_SIDE, MAX_WIDTH);
            return original != null && image.length <= png.length ? original : new Picture(png, ".png");
        } catch (ConversionUnavailableException | ConversionTimeoutException unusable) {
            run.setBrowserFailed();
            return original;
        } catch (BusinessRuleException refused) {
            return null;
        }
    }

    /**
     * The largest size any part of the file states, read without decoding it: {@code format} is null for a GIF, whose
     * screen and first frame have a size of their own, and a JPEG can show ImageIO another size than its first header.
     */
    private static long pixels(byte[] image, ImageContent.Format format) throws IOException {
        long stated = format == null ? littleEndian(image, 6) * littleEndian(image, 8) : area(ImageContent.dimensions(image));
        if (format == ImageContent.Format.WEBP || format == ImageContent.Format.AVIF) return stated;
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(image))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("No reader for the picture");
            var reader = readers.next();
            try {
                reader.setInput(input);
                return Math.max(stated, (long) reader.getWidth(0) * reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        }
    }

    private static long area(ImageContent.Dimensions size) { return (long) size.width() * size.height(); }

    private static long littleEndian(byte[] data, int offset) throws IOException {
        if (data.length < offset + 2) throw new IOException("The picture ends in its header");
        return (data[offset] & 0xFF) | (data[offset + 1] & 0xFF) << 8;
    }

    private static Picture unscaled(byte[] image, String extension) {
        return image.length <= MAX_UNSCALED_BYTES ? new Picture(image, extension) : null;
    }

    private static boolean hasExif(byte[] jpeg) {
        return new String(jpeg, StandardCharsets.ISO_8859_1).contains("Exif\0\0");
    }

    /** Decodes every picture, so that a damaged one is noticed also when it is small. */
    private static byte[] shrink(byte[] image, ImageContent.Format format) throws IOException {
        var picture = ImageIO.read(new ByteArrayInputStream(image));
        if (picture == null) throw new IOException("No reader for the picture");
        if (picture.getWidth() <= MAX_WIDTH) return image;
        boolean png = format == ImageContent.Format.PNG;
        int height = Math.max(1, Math.round((float) picture.getHeight() * MAX_WIDTH / picture.getWidth()));
        var small = new BufferedImage(MAX_WIDTH, height, png ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(picture, 0, 0, MAX_WIDTH, height, null);
        graphics.dispose();
        var out = new ByteArrayOutputStream();
        return ImageIO.write(small, png ? "png" : "jpg", out) && out.size() < image.length ? out.toByteArray() : image;
    }
}
