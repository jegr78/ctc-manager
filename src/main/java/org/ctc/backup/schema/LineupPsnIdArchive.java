package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;

/** The PSN ID chosen for a match exists from schema 31 on. */
public final class LineupPsnIdArchive {

    public static final int PSN_ID_VERSION = 31;
    private static final int MAX_LENGTH = 255;

    private LineupPsnIdArchive() {
    }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!"race_lineups".equals(table) || !row.hasNonNull("psnId")) {
            return row;
        }
        if (version < PSN_ID_VERSION) {
            throw new IllegalArgumentException("A lineup PSN ID requires backup schema 31");
        }
        var value = row.get("psnId");
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Invalid lineup PSN ID");
        }
        return row;
    }
}
