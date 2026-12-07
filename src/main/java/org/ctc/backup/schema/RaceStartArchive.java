package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/** Race starts are UTC instants from schema 29; older archives hold London wall-clock time. */
public final class RaceStartArchive {

    public static final int UTC_START_VERSION = 29;
    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    private RaceStartArchive() {
    }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!"races".equals(table)) {
            return row;
        }
        if (!(row instanceof ObjectNode object)) {
            throw new IllegalArgumentException("Race row must be an object");
        }
        var copy = object.deepCopy();
        var value = copy.get("dateTime");
        if (value == null || value.isNull()) {
            copy.putNull("dateTime");
            return copy;
        }
        try {
            var start = version < UTC_START_VERSION
                    ? LocalDateTime.parse(value.asText()).atZone(LONDON).toInstant()
                    : Instant.parse(value.asText());
            copy.put("dateTime", start.toString());
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("Invalid race start for backup schema " + version, invalid);
        }
        return copy;
    }
}
