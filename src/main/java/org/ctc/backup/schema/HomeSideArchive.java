package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Since schema 39 a playoff matchup can carry a home side set by hand. */
public final class HomeSideArchive {
    public static final int HOME_SIDE_VERSION = 39;
    /** Archives from this schema on come from a database that V68 aligned, and their sides are final. */
    public static final int ALIGNED_RACES_VERSION = 38;
    private static final String FIELD = "manualTeam2Home";

    private HomeSideArchive() { }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("playoff_matchups")) return row;
        if (version < HOME_SIDE_VERSION) {
            ObjectNode matchup = row.deepCopy();
            return matchup.putNull(FIELD);
        }
        var value = row.get(FIELD);
        if (value == null || !value.isNull() && !value.isBoolean()) throw new IllegalArgumentException("Invalid home side of a playoff matchup");
        return row;
    }
}
