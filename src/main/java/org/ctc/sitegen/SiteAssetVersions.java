package org.ctc.sitegen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Appends {@code ?v=} and a content hash to every link, script and image reference that names a file of the
 * generated site, so a changed asset gets a new URL; any other reference stays as written.
 */
final class SiteAssetVersions {

    private static final Pattern TAG = Pattern.compile("<(?:link|script|img)\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern REFERENCE = Pattern.compile("(\\s(?:href|src)=\")([^\"]*)(\")", Pattern.CASE_INSENSITIVE);

    private SiteAssetVersions() {
    }

    // Edits the serialized text instead of reparsing, so a page changes only by its version queries.
    static void apply(Path site) throws IOException {
        var root = site.toAbsolutePath().normalize();
        var versions = new HashMap<Path, String>();
        List<Path> pages;
        try (var files = Files.walk(root)) {
            pages = files.filter(file -> file.toString().endsWith(".html") && Files.isRegularFile(file)).toList();
        }
        for (var page : pages) {
            var html = Files.readString(page, StandardCharsets.UTF_8);
            var rendered = replace(TAG, html, tag -> replace(REFERENCE, tag.group(), reference -> {
                var version = version(root, page.getParent(), reference.group(2), versions);
                return version == null
                        ? reference.group()
                        : reference.group(1) + reference.group(2) + "?v=" + version + reference.group(3);
            }));
            if (!rendered.equals(html)) {
                Files.writeString(page, rendered, StandardCharsets.UTF_8);
            }
        }
    }

    private static String version(Path root, Path directory, String value, Map<Path, String> versions) throws IOException {
        Path file;
        try {
            file = (value.startsWith("/") ? root.resolve(value.substring(1)) : directory.resolve(value)).normalize();
        } catch (InvalidPathException notAPath) {
            return null;
        }
        if (!file.startsWith(root) || file.toString().endsWith(".html") || !Files.isRegularFile(file)) {
            return null;
        }
        var known = versions.get(file);
        if (known != null) {
            return known;
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
            var version = HexFormat.of().formatHex(digest).substring(0, 10);
            versions.put(file, version);
            return version;
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private interface Replacement {
        String apply(Matcher match) throws IOException;
    }

    private static String replace(Pattern pattern, String text, Replacement replacement) throws IOException {
        var matcher = pattern.matcher(text);
        var result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement.apply(matcher)));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
