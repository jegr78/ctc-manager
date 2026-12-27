package org.ctc.sitegen.model;

/** A team's logo below the site root, null without one, and its color as {@code #rrggbb}. */
public record TeamLook(String logo, String color) {

    static final TeamLook UNKNOWN = new TeamLook(null, TeamColor.NEUTRAL);

    /** The custom property a table row carries. */
    public String getStyle() {
        return "--team:" + color;
    }
}
