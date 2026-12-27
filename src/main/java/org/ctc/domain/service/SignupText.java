package org.ctc.domain.service;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
import org.ctc.discord.dto.DiscordSnowflake;
import org.ctc.domain.exception.SignupRejectedException;
import org.ctc.domain.exception.SignupRejectedException.Reason;

/** Checks names that people enter, brings them into one readable form and compares them. */
public final class SignupText {

    /** Separators and the characters that count as letters or symbols but look blank. */
    private static final Pattern BLANKS = Pattern.compile("[\\p{Z}\\u115F\\u1160\\u3164\\uFFA0\\u2800]+");
    private static final Pattern FORBIDDEN = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\u2028\\u2029]");

    private static final Pattern COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Pattern DISCORD_ID = Pattern.compile("[0-9]{17,20}");
    private static final Pattern INVISIBLE_MARKS = Pattern.compile("[\\u034F\\uFE00-\\uFE0F]");

    private SignupText() {
    }

    /** Whether a stored name has the form {@link #requiredName} returns. */
    public static boolean isName(String value, int limit) {
        return isText(value, limit) && hasLetterOrDigit(value);
    }

    /** Whether a stored text has the form {@link #optional} returns for a text that is not blank. */
    public static boolean isText(String value, int limit) {
        return value != null && !value.isEmpty() && value.length() <= limit && !hasForbiddenCharacter(value) && normalized(value).equals(value);
    }

    /** Whether the value is a six digit hex color such as #ffdd00. */
    public static boolean isColor(String value) {
        return value != null && COLOR.matcher(value).matches();
    }

    /** Whether the value is a Discord ID of 17 to 20 digits. */
    public static boolean isDiscordId(String value) {
        return value != null && DISCORD_ID.matcher(value).matches();
    }

    /** The normalised text, refused at the field when it is missing, too long or has no letter or digit. */
    static String requiredName(String field, String label, String value, int limit) {
        String text = optional(field, label, value, limit);
        if (text == null) throw invalid(field, label + " is required.");
        if (!hasLetterOrDigit(text)) throw invalid(field, label + " must contain a letter or a digit.");
        return text;
    }

    /** The normalised text, or null when it is blank. */
    static String optional(String field, String label, String value, int limit) {
        if (value == null) return null;
        // Normalising a very long text is slow, and no useful one shrinks this much.
        boolean endless = value.length() > 10 * limit;
        if (!endless && hasForbiddenCharacter(value)) {
            throw invalid(field, label + " contains a line break or an invisible character.");
        }
        String text = endless ? value : normalized(value);
        if (text.length() > limit) throw invalid(field, label + " can have at most " + limit + " characters.");
        return text.isEmpty() ? null : text;
    }

    /** The user ID without surrounding blanks, or null when it is blank. */
    static String discordUserId(String field, String who, String value) {
        if (value == null || value.isBlank()) return null;
        String userId = value.strip();
        if (!userId.matches(DiscordSnowflake.PATTERN)) {
            throw invalid(field, "Discord user ID of " + who + " must have 17 to 20 digits.");
        }
        return userId;
    }

    /** A six digit hex color, or null when it is blank. */
    static String color(String field, String value) {
        if (value == null || value.isBlank()) return null;
        String color = value.strip();
        if (!isColor(color)) throw invalid(field, "Enter the color as a hex value such as #ffdd00.");
        return color;
    }

    static SignupRejectedException invalid(String field, String message) {
        return new SignupRejectedException(Reason.INVALID, field, message);
    }

    /** Composed letters, single spaces and none at the ends; empty when nothing visible remains. */
    static String normalized(String text) {
        return BLANKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFC)).replaceAll(" ").strip();
    }

    /** Whether the text holds a line break, a control or format character or half a surrogate pair. */
    static boolean hasForbiddenCharacter(String text) {
        return FORBIDDEN.matcher(text).find();
    }

    static boolean hasLetterOrDigit(String text) {
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    /** Equal for texts that differ only in case, width, ligatures or invisible marks. */
    public static String key(String text) {
        String folded = Normalizer.normalize(INVISIBLE_MARKS.matcher(text).replaceAll(""), Normalizer.Form.NFKC)
                .toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
        return Normalizer.normalize(folded, Normalizer.Form.NFKC);
    }
}
