package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Since schema 41 a playoff matchup carries a stream link and a streamer. */
public final class BroadcastArchive {
    private static final int BROADCAST_VERSION = 41;

    private BroadcastArchive() { }

    /** Checks the length only, because a link stored as other text stays stored. */
    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("playoff_matchups")) return row;
        if (version < BROADCAST_VERSION) {
            ObjectNode matchup = row.deepCopy();
            return matchup.putNull("streamLink").putNull("streamer");
        }
        require(row, "streamLink", 500);
        require(row, "streamer", 100);
        return row;
    }

    private static void require(JsonNode row, String field, int length) {
        var value = row.get(field);
        if (value == null || !value.isNull() && (!value.isTextual() || value.textValue().length() > length)) {
            throw new IllegalArgumentException("Invalid " + field + " of a playoff matchup");
        }
    }
}
