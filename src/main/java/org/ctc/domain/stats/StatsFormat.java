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
}
