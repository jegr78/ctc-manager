package org.ctc.domain.service;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Brings names that strangers enter into one readable form and compares them. */
final class SignupText {

    /** Separators and the characters that count as letters or symbols but look blank. */
    private static final Pattern BLANKS = Pattern.compile("[\\p{Z}\\u115F\\u1160\\u3164\\uFFA0\\u2800]+");
    private static final Pattern FORBIDDEN = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\u2028\\u2029]");

    private SignupText() {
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

    /** Equal for texts that differ only in case, width or ligatures. */
    static String key(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
        return Normalizer.normalize(folded, Normalizer.Form.NFKC);
    }
}
