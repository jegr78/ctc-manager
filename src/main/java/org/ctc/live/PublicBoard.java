package org.ctc.live;

import java.util.List;

/**
 * The public live page's view of a pairing: display data only, no ids or references. Scores and teams follow the
 * pairing's team order. {@code updatedAt} is an ISO-8601 instant or null.
 */
public record PublicBoard(String title, Side first, Side second, List<Leg> legs, Current current, Score total,
                          boolean totalProvisional, String updatedAt) {

    public static final String FINAL = "Final";
    public static final String LIVE = "Live";
    public static final String UPCOMING = "Upcoming";

    /** {@code color} is a hex colour or null. */
    public record Side(String shortName, String color) { }

    public record Score(int first, int second) { }

    /** {@code provisional} only for the live leg: an upcoming leg has no score yet to qualify. */
    public record Leg(String label, String status, Score points, boolean provisional, boolean current) { }

    public record Current(String label, String status, Score points, boolean provisional, List<Row> rows) { }

    /** {@code color} is the hex colour of the driver's team or null. */
    public record Row(Integer position, String psnId, String team, String color, Integer quali, boolean fastestLap,
                      int points, String outcome) { }
}
