package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import org.ctc.domain.model.RaceDistanceUnit;

/** The race distance unit of a season exists from schema 33 on. Every older season raced by laps. */
public final class RaceDistanceArchive {

    public static final int DISTANCE_VERSION = 33;

    private RaceDistanceArchive() {
    }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!"seasons".equals(table)) return row;
        if (!(row instanceof ObjectNode season)) throw new IllegalArgumentException("Season row must be an object");
        var value = season.get("raceDistanceUnit");
        if (version >= DISTANCE_VERSION) {
            unit(season);
            return season;
        }
        if (value != null && !value.isNull() && !RaceDistanceUnit.LAPS.name().equals(value.asText())) {
            throw new IllegalArgumentException("A race distance in minutes requires backup schema 33");
        }
        return season.deepCopy().put("raceDistanceUnit", RaceDistanceUnit.LAPS.name());
    }

    public static RaceDistanceUnit unit(JsonNode season) {
        var value = season.get("raceDistanceUnit");
        return Arrays.stream(RaceDistanceUnit.values()).filter(unit -> value != null && value.isTextual() && unit.name().equals(value.asText()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Invalid race distance unit of a season"));
    }
}
