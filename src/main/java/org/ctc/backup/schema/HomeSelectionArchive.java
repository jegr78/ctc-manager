package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Schema 36 lets a season allow repeated cars and tracks; every earlier season limited them. */
public final class HomeSelectionArchive {
    private static final int HOME_SELECTION_VERSION = 36;
    private static final String FIELD = "homeSelectionsOnce";

    private HomeSelectionArchive() { }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("seasons")) return row;
        if (version < HOME_SELECTION_VERSION) {
            ObjectNode season = row.deepCopy();
            return season.put(FIELD, true);
        }
        if (!row.path(FIELD).isBoolean()) throw new IllegalArgumentException("Invalid home selection limit of a season");
        return row;
    }
}
