package org.ctc.sitegen;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ConversionTimeoutException;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.ImagePixels;
import org.ctc.domain.service.PngConverter;
import org.ctc.util.LogSanitizer;

/**
 * Brings car and track pictures from the upload directory into the site assets, small enough for a tile. No picture
 * carries metadata, because it can state its author, its place or its software.
 */
@Slf4j
final class SitePictures {
    static final int MAX_WIDTH = 640;
    /** A larger file is always written anew. */
    static final int MAX_UNSCALED_BYTES = 1_000_000;
    static final int MAX_SIDE = 16_384;

    private SitePictures() { }

    /** A picture as it goes to the site, with the extension that names its real format. */
    record Picture(byte[] content, String extension) { }

    /**
     * Copies the picture behind an {@code /uploads/} URL at most {@link #MAX_WIDTH} wide and returns its path below the
     * site root; null when {@link SiteLogos#source} finds none, or when it is unreadable or can be neither rewritten nor
     * freed from its metadata. A wide GIF becomes a still PNG. Once the browser of the converter fails, the rest of the
     * {@code run} goes on without it.
     */
    static String copy(String uploadDir, String url, Path outPath, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        try {
            Path source = SiteLogos.source(uploadDir, url);
            if (source == null) return null;
            var picture = prepared(Files.readAllBytes(source), converter, run);
            if (picture == null) {
                log.warn("Leaving out a picture that is unreadable or cannot be scaled: {}", LogSanitizer.sanitize(url));
                return null;
            }
            String stored = SiteLogos.below(uploadDir, source);
            String page = "assets/img/pictures/" + (ofFormat(stored, picture.extension()) ? stored : stored + picture.extension());
            Path target = outPath.resolve(page);
            Files.createDirectories(Objects.requireNonNull(target.getParent()));
            Files.write(target, picture.content());
            return page;
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to copy picture: {}", LogSanitizer.sanitize(url), e);
            return null;
        }
    }

    private static boolean ofFormat(String name, String extension) {
        try {
            return ImageContent.Format.ofFilename(name).extension().equals(extension);
        } catch (IllegalArgumentException other) {
            return name.toLowerCase(Locale.ROOT).endsWith(extension);
        }
    }

    private static Picture prepared(byte[] image, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        if (ImageContent.jpegScans(image) > ImageContent.MAX_JPEG_SCANS) return null;
        var format = ImageContent.detect(image);
        boolean gif = ImageContent.isGif(image);
        if (format == null && !gif || ImagePixels.problem(image) != null) return null;
        boolean jpeg = format == ImageContent.Format.JPEG;
        if (format == ImageContent.Format.WEBP || format == ImageContent.Format.AVIF) {
            boolean publishable = image.length <= MAX_UNSCALED_BYTES && ImageMetadata.removed(image) != null;
            return converted(image, publishable ? new Picture(image, format.extension()) : null, MAX_WIDTH, converter, run);
        }
        byte[] cleaned = ImageMetadata.removed(image);
        try {
            var picture = ImagePixels.decode(image);
            if (picture == null) throw new IOException("No reader for the picture");
            if (cleaned != null && picture.getWidth() <= MAX_WIDTH && image.length <= MAX_UNSCALED_BYTES) {
                return new Picture(cleaned, gif ? ".gif" : format.extension());
            }
            // Only the converter applies the orientation of a picture.
            if (ImageMetadata.isTurned(cleaned == null ? image : cleaned)) return converted(image, null, MAX_WIDTH, converter, run);
            if (format == ImageContent.Format.PNG && ImageMetadata.holds(image, "iCCP")) {
                // ImageIO ignores the colour profile of a PNG, so it only stands in for the converter.
                var coloured = converted(image, null, MAX_WIDTH, converter, run);
                if (coloured != null) return coloured;
            }
            return new Picture(drawn(picture, jpeg), jpeg ? format.extension() : ".png");
        } catch (IOException | RuntimeException unreadable) {
            log.debug("ImageIO cannot read a {} picture, trying the converter", gif ? "GIF" : format, unreadable);
            return gif ? null : converted(image, null, MAX_WIDTH, converter, run);
        }
    }

    /**
     * The picture of the converter with at most {@code maxResultSide} pixels per side, or the {@code original} when that
     * is smaller or there is no browser.
     */
    static Picture converted(byte[] image, Picture original, int maxResultSide, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        if (run.isBrowserFailed() || ImageContent.isAnimated(image)) return original;
        try {
            byte[] png = converter.reencode(image, MAX_SIDE, maxResultSide);
            return original != null && image.length <= png.length ? original : new Picture(png, ".png");
        } catch (ConversionUnavailableException | ConversionTimeoutException unusable) {
            run.setBrowserFailed();
            return original;
        } catch (BusinessRuleException refused) {
            return null;
        }
    }

    /** The picture at most {@link #MAX_WIDTH} wide as JPEG or PNG. */
    private static byte[] drawn(BufferedImage picture, boolean jpeg) throws IOException {
        int width = Math.min(MAX_WIDTH, picture.getWidth());
        int height = Math.max(1, Math.round((float) picture.getHeight() * width / picture.getWidth()));
        var small = new BufferedImage(width, height, jpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        var graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(picture, 0, 0, width, height, null);
        graphics.dispose();
        var out = new ByteArrayOutputStream();
        if (!ImageIO.write(small, jpeg ? "jpg" : "png", out)) throw new IOException("No writer for the picture");
        return out.toByteArray();
    }
}
