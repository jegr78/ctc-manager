package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.PngConverter;
import org.ctc.util.LogSanitizer;

/** Copies team logos from the upload directory into the site assets and finds the files behind upload URLs. */
@Slf4j
final class SiteLogos {
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("png", "jpg", "jpeg", "webp", "avif", "gif", "svg");

    /** The limit of an upload; the publication refuses the whole site when a file is too large. */
    static final int MAX_CONVERTED_BYTES = 10 * 1024 * 1024;

    /** For a photo whose PNG would be too large, as for the logos of signups. */
    private static final int SMALLER_SIDE = 1024;

    private SiteLogos() { }

    /**
     * Brings the logo behind an {@code /uploads/} URL without its metadata, otherwise unchanged, to
     * {@code assets/img/logos/} and returns its path below {@code assetsPath}, with {@code .png} behind the name when only
     * new pixels help. A logo that cannot be freed from its metadata is copied as it is, with a warning in the
     * {@code run}, so that it does not vanish from the site. Null without a logo, for a missing file, a non-image
     * extension or a path outside the uploads or inside race uploads.
     */
    static String copy(String uploadDir, String logoUrl, Path outPath, String assetsPath, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        try {
            Path logoFile = source(uploadDir, logoUrl);
            if (logoFile == null) return null;
            byte[] original = Files.readAllBytes(logoFile);
            // The UUID-prefixed subdirectory keeps equal file names of different teams apart.
            String relativePart = below(uploadDir, logoFile);
            byte[] content = ImageMetadata.removed(original);
            if (content == null) {
                content = converted(original, converter, run);
                if (content != null) {
                    relativePart += ".png";
                } else {
                    content = original;
                    log.warn("Publishing a logo that cannot be freed from its metadata: {}", LogSanitizer.sanitize(logoUrl));
                    run.addWarning("The logo " + relativePart + " is on the site as it was uploaded, because its metadata could not be removed. "
                            + "Upload it again as PNG to remove author and place.");
                }
            }
            Path target = outPath.resolve("assets").resolve("img").resolve("logos").resolve(relativePart);
            Files.createDirectories(Objects.requireNonNull(target.getParent()));
            Files.write(target, content);
            log.debug("Copied logo: {} -> {}", logoFile, target);
            return assetsPath + "/img/logos/" + relativePart;
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to copy logo: {}", LogSanitizer.sanitize(logoUrl), e);
            return null;
        }
    }

    private static byte[] converted(byte[] image, PngConverter converter, SiteGeneratorService.GenerationResult run) {
        if (ImageContent.detect(image) == null) return null;
        for (int side : new int[] {SitePictures.MAX_SIDE, SMALLER_SIDE}) {
            var picture = SitePictures.converted(image, null, side, converter, run);
            if (picture == null) return null;
            if (picture.content().length <= MAX_CONVERTED_BYTES) return picture.content();
        }
        return null;
    }

    /** The path of a {@link #source} below the upload directory, which cannot lead out of the directory it is copied to. */
    static String below(String uploadDir, Path source) {
        return Path.of(uploadDir).toAbsolutePath().normalize().relativize(source).toString().replace('\\', '/');
    }

    /** The image file behind an {@code /uploads/} URL, null under the conditions of {@link #copy}. */
    static Path source(String uploadDir, String url) {
        if (uploadDir == null || url == null || !url.startsWith("/uploads/")) {
            return null;
        }
        var extension = url.substring(url.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!IMAGE_EXTENSIONS.contains(extension)) {
            log.warn("Skipping upload without an image extension: {}", LogSanitizer.sanitize(url));
            return null;
        }
        try {
            Path uploadBase = Path.of(uploadDir).toAbsolutePath().normalize();
            Path file = uploadBase.resolve(url.substring("/uploads/".length())).normalize();
            if (!file.startsWith(uploadBase)) {
                log.warn("Path traversal attempt in upload URL: {}", LogSanitizer.sanitize(url));
                return null;
            }
            if (!Files.exists(file)) {
                log.warn("Uploaded image not found, skipping: {}", LogSanitizer.sanitize(url));
                return null;
            }
            Path realBase = uploadBase.toRealPath();
            Path realFile = file.toRealPath();
            boolean raceUpload = file.startsWith(uploadBase.resolve("races")) || !realFile.startsWith(realBase)
                    || realFile.startsWith(realBase.resolve("races"));
            return raceUpload ? null : file;
        } catch (IOException e) {
            log.warn("Failed to read uploaded image: {}", LogSanitizer.sanitize(url), e);
            return null;
        }
    }
}
