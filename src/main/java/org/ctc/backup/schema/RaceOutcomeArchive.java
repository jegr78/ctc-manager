package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;

/** Schema 35 adds how a driver's race ended; every earlier result finished or was disqualified. */
public final class RaceOutcomeArchive {
    public static final int RACE_OUTCOME_VERSION = 35;
    private static final Set<String> STORED = Set.of("FINISHED", "DNF", "DNS");
    private static final Set<String> ZERO_FOR_DNS = Set.of("position", "qualiPosition", "pointsRace", "pointsQuali", "pointsFl", "pointsTotal");

    private RaceOutcomeArchive() { }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        if (!table.equals("race_results")) return row;
        if (version < RACE_OUTCOME_VERSION) {
            ObjectNode normalized = row.deepCopy();
            return normalized.put("outcome", "FINISHED").put("dnfWithoutPoints", false).put("dsqKeepsPoints", false);
        }
        var outcome = row.path("outcome");
        if (!outcome.isTextual() || !STORED.contains(outcome.textValue()) || !row.path("dnfWithoutPoints").isBoolean()
                || !row.path("dsqKeepsPoints").isBoolean()) {
            throw new IllegalArgumentException("Invalid race outcome in the archive");
        }
        if (row.path("dnfWithoutPoints").booleanValue() && !outcome.textValue().equals("DNF")
                || row.path("dsqKeepsPoints").booleanValue() && !row.path("disqualified").asBoolean()) {
            throw new IllegalArgumentException("A race point choice does not fit the race outcome in the archive");
        }
        if (outcome.textValue().equals("DNS") && (row.path("disqualified").asBoolean() || row.path("fastestLap").asBoolean()
                || ZERO_FOR_DNS.stream().anyMatch(field -> row.path(field).asInt(-1) != 0))) {
            throw new IllegalArgumentException("A driver who did not start has a position, points or a DSQ in the archive");
        }
        return row;
    }
}
