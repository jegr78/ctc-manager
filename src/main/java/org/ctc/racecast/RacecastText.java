package org.ctc.racecast;

/** Fits text into a contract field: racecast drops a whole element whose string is too long or holds a control character. */
public final class RacecastText {

    private RacecastText() { }

    public static String limit(String text, int maxCharacters) {
        if (text == null) return "";
        var builder = new StringBuilder();
        text.codePoints().map(c -> Character.isISOControl(c) ? ' ' : c).forEach(builder::appendCodePoint);
        var clean = builder.toString().replaceAll(" {2,}", " ").strip();
        if (clean.codePointCount(0, clean.length()) <= maxCharacters) return clean;
        var end = clean.offsetByCodePoints(0, maxCharacters - 1);
        return clean.substring(0, end).stripTrailing() + "…";
    }
}
