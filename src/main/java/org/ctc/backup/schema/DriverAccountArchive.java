package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Since schema 45 a driver can be marked as not on Discord. */
public final class DriverAccountArchive {

    private DriverAccountArchive() { }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("drivers")) return row;
        if (version < BackupSchema.DRIVER_ACCOUNTS_VERSION) {
            ObjectNode driver = row.deepCopy();
            return driver.put("notOnDiscord", false);
        }
        if (!row.path("notOnDiscord").isBoolean()) throw new IllegalArgumentException("Invalid Discord mark of a driver");
        return row;
    }
}
