package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Placement matches marked as not played exist from schema 37 on. */
public final class NotPlayedArchive {
    private static final int NOT_PLAYED_VERSION = 37;
    private static final String FIELD = "notPlayed";

    private NotPlayedArchive() { }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("playoff_matchups")) return row;
        if (version < NOT_PLAYED_VERSION) {
            ObjectNode matchup = row.deepCopy();
            return matchup.put(FIELD, false);
        }
        if (!row.path(FIELD).isBoolean()) throw new IllegalArgumentException("Invalid not played mark of a playoff matchup");
        if (row.path(FIELD).booleanValue() && (row.hasNonNull("winner") || row.hasNonNull("walkoverTeam") || row.path("bye").asBoolean(false)
                || !row.hasNonNull("team1") || !row.hasNonNull("team2"))) {
            throw new IllegalArgumentException("A match that was not played needs two teams and has no decision");
        }
        return row;
    }
}
