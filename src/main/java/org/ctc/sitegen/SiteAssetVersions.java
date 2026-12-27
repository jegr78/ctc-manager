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
 * Appends {@code ?v=} and a content hash to every link, script and image reference and every stylesheet
 * {@code url()} that names a file of the generated site, so a changed asset gets a new URL; any other reference
 * stays as written.
 */
final class SiteAssetVersions {

    private static final Pattern TAG = Pattern.compile("<(?:link|script|img)\\b(?:\"[^\"]*\"|'[^']*'|[^'\">])*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REFERENCE = Pattern.compile("(\\s(?:href|src)=\")([^\"]*)(\")", Pattern.CASE_INSENSITIVE);
    private static final Pattern STYLESHEET_URL = Pattern.compile("(url\\(\\s*(['\"]?))([^'\"()\\s]+)(\\2\\s*\\))",
            Pattern.CASE_INSENSITIVE);

    private SiteAssetVersions() {
    }

    /** {@code publicRoot} is the site's own absolute URL without a trailing slash, or null; references below it count as its files. */
    // Edits the serialized text instead of reparsing, so a page changes only by its version queries.
    static void apply(Path site, String publicRoot) throws IOException {
        var root = site.toAbsolutePath().normalize();
        var versions = new HashMap<Path, String>();
        // Stylesheets first, so a page links the hash of the rewritten stylesheet.
        for (var stylesheet : files(root, ".css")) {
            var css = Files.readString(stylesheet, StandardCharsets.UTF_8);
            var rendered = replace(STYLESHEET_URL, css, url -> {
                var version = url.group(3).endsWith(".css") ? null : version(root, stylesheet.getParent(), url.group(3), versions);
                return version == null ? url.group() : url.group(1) + url.group(3) + "?v=" + version + url.group(4);
            });
            if (!rendered.equals(css)) {
                Files.writeString(stylesheet, rendered, StandardCharsets.UTF_8);
            }
        }
        for (var page : files(root, ".html")) {
            var html = Files.readString(page, StandardCharsets.UTF_8);
            var rendered = replace(TAG, html, tag -> replace(REFERENCE, tag.group(), reference -> {
                var version = version(root, page.getParent(), local(reference.group(2), publicRoot), versions);
                return version == null
                        ? reference.group()
                        : reference.group(1) + reference.group(2) + "?v=" + version + reference.group(3);
            }));
            if (!rendered.equals(html)) {
                Files.writeString(page, rendered, StandardCharsets.UTF_8);
            }
        }
    }

    private static String local(String reference, String publicRoot) {
        return publicRoot != null && reference.startsWith(publicRoot + "/") ? reference.substring(publicRoot.length()) : reference;
    }

    private static List<Path> files(Path root, String extension) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(file -> file.toString().endsWith(extension) && Files.isRegularFile(file)).toList();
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
