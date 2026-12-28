package org.ctc.sitegen;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.ImagePixels;
import org.ctc.domain.service.PngConverter;

/**
 * Brings car and track pictures from the upload directory into the site assets, small enough for a tile. Only newly
 * written pixels are published, because an original can state its author, its place or its software.
 */
@Slf4j
final class SitePictures {
    static final int MAX_WIDTH = 640;
    /** A WebP or AVIF file without metadata is copied up to this size when it cannot be converted or would grow. */
    static final int MAX_UNSCALED_BYTES = 1_000_000;
    private static final int MAX_SIDE = 16_384;

    private SitePictures() { }

    /** A picture as it goes to the site, with the extension that names its real format. */
    private record Picture(byte[] content, String extension) { }

    /**
     * Copies the picture behind an {@code /uploads/} URL at most {@link #MAX_WIDTH} wide and returns its path below the
     * site root; null when {@link SiteLogos#source} finds none, or when it is unreadable or can be neither rewritten nor
     * copied as it is. A GIF becomes a still PNG. Once the browser of the converter fails, the rest of the {@code run} goes on without it.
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

    private static Picture prepared(byte[] image, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        if (ImageContent.jpegScans(image) > ImageContent.MAX_JPEG_SCANS) return null;
        var format = ImageContent.detect(image);
        boolean gif = ImageContent.isGif(image);
        if (format == null && !gif || ImagePixels.problem(image) != null) return null;
        boolean jpeg = format == ImageContent.Format.JPEG;
        if (format == ImageContent.Format.WEBP || format == ImageContent.Format.AVIF) {
            boolean publishable = image.length <= MAX_UNSCALED_BYTES && !holdsMetadata(image);
            return converted(image, publishable ? new Picture(image, format.extension()) : null, converter, run);
        }
        // Only the converter applies the orientation of a photo.
        if (jpeg && holds(image, "Exif\0\0")) return converted(image, null, converter, run);
        if (format == ImageContent.Format.PNG && holds(image, "iCCP")) {
            // ImageIO ignores the colour profile of a PNG, so it only stands in for the converter.
            var picture = converted(image, null, converter, run);
            if (picture != null) return picture;
        }
        try {
            return new Picture(rewritten(image, jpeg), jpeg ? format.extension() : ".png");
        } catch (IOException | RuntimeException unreadable) {
            log.debug("ImageIO cannot read a {} picture, trying the converter", gif ? "GIF" : format, unreadable);
            return gif ? null : converted(image, null, converter, run);
        }
    }

    /** The picture of the converter, or the {@code original} when that is smaller or there is no browser. */
    private static Picture converted(byte[] image, Picture original, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        if (run.isBrowserFailed() || ImageContent.isAnimated(image)) return original;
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

    /** Whether a WebP or AVIF file names a part for EXIF, XMP or other data beside its pictures. */
    private static boolean holdsMetadata(byte[] image) {
        return Stream.of("EXIF", "XMP ", "Exif", "mime", "uuid", "udta").anyMatch(name -> holds(image, name));
    }

    private static boolean holds(byte[] image, String text) {
        return new String(image, StandardCharsets.ISO_8859_1).contains(text);
    }

    /** The pixels at most {@link #MAX_WIDTH} wide, as JPEG or PNG; those of a PNG or GIF of that size stay exactly the same. */
    private static byte[] rewritten(byte[] image, boolean jpeg) throws IOException {
        var picture = ImagePixels.decode(image);
        if (picture == null) throw new IOException("No reader for the picture");
        var out = new ByteArrayOutputStream();
        boolean written = ImageIO.write(jpeg || picture.getWidth() > MAX_WIDTH ? drawn(picture, jpeg) : picture, jpeg ? "jpg" : "png", out);
        if (!written) throw new IOException("No writer for the picture");
        return out.toByteArray();
    }

    private static BufferedImage drawn(BufferedImage picture, boolean jpeg) {
        int width = Math.min(MAX_WIDTH, picture.getWidth());
        int height = Math.max(1, Math.round((float) picture.getHeight() * width / picture.getWidth()));
        var small = new BufferedImage(width, height, jpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        var graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(picture, 0, 0, width, height, null);
        graphics.dispose();
        return small;
    }
}
