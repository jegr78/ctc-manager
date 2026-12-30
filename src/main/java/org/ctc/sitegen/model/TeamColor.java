package org.ctc.sitegen.model;

import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Picks the color that stands for a team on the dark cards of the public site. */
public final class TeamColor {

    public static final String NEUTRAL = "#8f8f8f";

    private static final Pattern HEX = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final String CARD = "#171717";
    private static final double VISIBLE_CONTRAST = 2;

    private TeamColor() {
    }

    /** The first color in {@code #rrggbb} form that stands out from the card, in lower case, else {@link #NEUTRAL}. */
    public static String visible(String primary, String secondary, String accent) {
        return Stream.of(primary, secondary, accent)
                .filter(color -> color != null && HEX.matcher(color).matches())
                .filter(TeamColor::standsOut)
                .map(color -> color.toLowerCase(Locale.ROOT)).findFirst().orElse(NEUTRAL);
    }

    /** Whether a pixel, laid over the card with its {@code opacity}, stands out from it. */
    public static boolean standsOut(int rgb, double opacity) {
        return standsOut(mix("#%06x".formatted(rgb & 0xFFFFFF), CARD, opacity));
    }

    private static boolean standsOut(String color) {
        return contrast(color, CARD) >= VISIBLE_CONTRAST;
    }

    /** The WCAG contrast ratio of two {@code #rrggbb} colors. */
    static double contrast(String first, String second) {
        double a = luminance(first) + 0.05;
        double b = luminance(second) + 0.05;
        return Math.max(a, b) / Math.min(a, b);
    }

    /** {@code share} of {@code color} over an opaque {@code background}. */
    static String mix(String color, String background, double share) {
        var mixed = new StringBuilder("#");
        for (int channel = 0; channel < 3; channel++) {
            mixed.append("%02x".formatted(Math.round(channel(color, channel) * share + channel(background, channel) * (1 - share))));
        }
        return mixed.toString();
    }

    private static double luminance(String color) {
        return 0.2126 * linear(channel(color, 0)) + 0.7152 * linear(channel(color, 1)) + 0.0722 * linear(channel(color, 2));
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static int channel(String color, int index) {
        return Integer.parseInt(color.substring(1 + 2 * index, 3 + 2 * index), 16);
    }
}
