package org.ctc.sitegen.model;

/**
 * A team's logo below the site root, null without one, whether it needs a light outline, and the team's color as
 * {@code #rrggbb}.
 */
public record TeamLook(String logo, boolean outlined, String color) {

    static final TeamLook UNKNOWN = new TeamLook(null, false, TeamColor.NEUTRAL);

    /** The custom property a table row carries. */
    public String getStyle() {
        return "--team:" + color;
    }
}
