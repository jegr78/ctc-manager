package org.ctc.domain.model;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.ctc.domain.exception.ValidationException;

/** Validated text of an info graphic: a required first title line, optional second line and footer, one to {@link #MAX_BULLETS} bullets. */
public record InfoGraphicContent(String titleLine1, String titleLine2, String footer, List<String> bullets) {
    public static final int MAX_TITLE = 20;
    public static final int MAX_FOOTER = 40;
    public static final int MAX_BULLET = 300;
    public static final int MAX_BULLETS = 14;
    public static final int MAX_SLUG = 60;

    public InfoGraphicContent {
        bullets = List.copyOf(bullets);
    }

    public static InfoGraphicContent of(String titleLine1, String titleLine2, String footer, String bulletText) {
        String first = trimToNull(titleLine1);
        if (first == null) throw new ValidationException("The first title line is required.");
        if (first.length() > MAX_TITLE) throw new ValidationException("A title line has at most " + MAX_TITLE + " characters.");
        String second = trimToNull(titleLine2);
        if (second != null && second.length() > MAX_TITLE) {
            throw new ValidationException("A title line has at most " + MAX_TITLE + " characters.");
        }
        String tagline = trimToNull(footer);
        if (tagline != null && tagline.length() > MAX_FOOTER) {
            throw new ValidationException("The footer has at most " + MAX_FOOTER + " characters.");
        }
        var bullets = parseBullets(bulletText);
        if (bullets.isEmpty()) throw new ValidationException("Enter at least one bullet.");
        if (bullets.size() > MAX_BULLETS) throw new ValidationException("An info graphic has at most " + MAX_BULLETS + " bullets.");
        if (bullets.stream().anyMatch(bullet -> bullet.length() > MAX_BULLET)) {
            throw new ValidationException("A bullet has at most " + MAX_BULLET + " characters.");
        }
        return new InfoGraphicContent(first, second, tagline, bullets);
    }

    public static List<String> parseBullets(String text) {
        if (text == null) return List.of();
        return Arrays.stream(text.split("\\R")).map(String::strip).filter(line -> !line.isEmpty()).toList();
    }

    public String bulletText() {
        return String.join("\n", bullets);
    }

    public static String slugBase(String titleLine1, String titleLine2) {
        String joined = (titleLine1 == null ? "" : titleLine1) + " " + (titleLine2 == null ? "" : titleLine2);
        String ascii = Normalizer.normalize(joined, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        String slug = trimHyphens(ascii.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-"));
        if (slug.length() > MAX_SLUG - 4) slug = trimHyphens(slug.substring(0, MAX_SLUG - 4));
        return slug.isEmpty() ? "info" : slug;
    }

    /** Lowercase ASCII letters and digits in groups joined by single hyphens, as {@link #slugBase} produces. */
    public static boolean isSlug(String text) {
        if (text.isEmpty() || text.charAt(0) == '-' || text.charAt(text.length() - 1) == '-') return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
            if (!allowed || (c == '-' && text.charAt(i - 1) == '-')) return false;
        }
        return true;
    }

    private static String trimHyphens(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && text.charAt(start) == '-') start++;
        while (end > start && text.charAt(end - 1) == '-') end--;
        return text.substring(start, end);
    }

    public static String uniqueSlug(String base, Set<String> taken) {
        if (!taken.contains(base)) return base;
        int suffix = 2;
        while (taken.contains(base + "-" + suffix)) suffix++;
        return base + "-" + suffix;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
