package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Since schema 43 a season registration says whether the driver is still in the roster. */
public final class RosterStateArchive {

    private RosterStateArchive() { }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("season_drivers")) return row;
        if (version < BackupSchema.ROSTER_STATE_VERSION) {
            ObjectNode driver = row.deepCopy();
            return driver.put("inRoster", true);
        }
        if (!row.path("inRoster").isBoolean()) throw new IllegalArgumentException("Invalid roster state of a season driver");
        return row;
    }
}
