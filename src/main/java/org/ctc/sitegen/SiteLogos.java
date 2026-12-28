package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/** Copies team logos from the upload directory into the site assets and finds the files behind upload URLs. */
@Slf4j
final class SiteLogos {
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("png", "jpg", "jpeg", "webp", "avif", "gif", "svg");

    private SiteLogos() { }

    /**
     * Copies the logo behind an {@code /uploads/} URL to {@code assets/img/logos/} and returns its path below
     * {@code assetsPath}; null without a logo, for a missing file, a non-image extension or a path outside the uploads
     * or inside race uploads.
     */
    static String copy(String uploadDir, String logoUrl, Path outPath, String assetsPath) {
        Path logoFile = source(uploadDir, logoUrl);
        if (logoFile == null) return null;
        try {
            // The UUID-prefixed subdirectory keeps equal file names of different teams apart.
            String relativePart = below(uploadDir, logoFile);
            Path target = outPath.resolve("assets").resolve("img").resolve("logos").resolve(relativePart);
            Files.createDirectories(target.getParent());
            Files.copy(logoFile, target, StandardCopyOption.REPLACE_EXISTING);
            log.debug("Copied logo: {} -> {}", logoFile, target);
            return assetsPath + "/img/logos/" + relativePart;
        } catch (IOException e) {
            log.warn("Failed to copy logo: {}", logoUrl, e);
            return null;
        }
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
            log.warn("Skipping upload without an image extension: {}", url);
            return null;
        }
        try {
            Path uploadBase = Path.of(uploadDir).toAbsolutePath().normalize();
            Path file = uploadBase.resolve(url.substring("/uploads/".length())).normalize();
            if (!file.startsWith(uploadBase)) {
                log.warn("Path traversal attempt in upload URL: {}", url);
                return null;
            }
            if (!Files.exists(file)) {
                log.warn("Uploaded image not found, skipping: {}", url);
                return null;
            }
            Path realBase = uploadBase.toRealPath();
            Path realFile = file.toRealPath();
            boolean raceUpload = file.startsWith(uploadBase.resolve("races")) || !realFile.startsWith(realBase)
                    || realFile.startsWith(realBase.resolve("races"));
            return raceUpload ? null : file;
        } catch (IOException e) {
            log.warn("Failed to read uploaded image: {}", url, e);
            return null;
        }
    }
}
