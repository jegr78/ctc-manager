package org.ctc.domain.stats;

import java.util.Locale;

/** The wording of stats figures, the same in the text and on the driver card. */
public final class StatsFormat {
    private StatsFormat() { }

    public static String count(int value, String noun) {
        return count(value, noun, noun + "s");
    }

    public static String count(int value, String noun, String plural) {
        return value + " " + (value == 1 ? noun : plural);
    }

    public static String decimal(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    public static String ordinal(int rank) {
        String suffix = rank % 100 >= 11 && rank % 100 <= 13 ? "th" : switch (rank % 10) { case 1 -> "st"; case 2 -> "nd"; case 3 -> "rd"; default -> "th"; };
        return rank + suffix;
    }
}
