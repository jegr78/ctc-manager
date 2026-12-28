package org.ctc.sitegen.model;

/** The grey ground of a heatmap cell, from dark for 0 to light for 1, and the text color that stands out from it. */
public record HeatGrey(int value) {
    /** Up to here white has the better contrast, beyond it black; both keep at least 4.5 to 1. */
    private static final int LIGHTEST_UNDER_WHITE = 117;

    public static HeatGrey of(double intensity) { return new HeatGrey((int) Math.round(42 + intensity * 188)); }

    public String getCss() { return value > LIGHTEST_UNDER_WHITE ? "st-light" : "st-dark"; }

    public String getStyle() { return "--shade:rgb(" + value + "," + value + "," + value + ")"; }
}
