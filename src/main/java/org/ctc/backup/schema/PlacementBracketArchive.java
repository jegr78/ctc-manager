package org.ctc.backup.schema;

import com.fasterxml.jackson.databind.JsonNode;

/** Placement rounds and the way of beaten teams exist from schema 32 on. */
public final class PlacementBracketArchive {

    public static final int PLACEMENT_VERSION = 32;

    private PlacementBracketArchive() {
    }

    public static JsonNode normalize(int version, String table, JsonNode row) {
        switch (table) {
            case "playoff_rounds" -> requireBestPlace(version, row.get("bestPlace"));
            case "playoff_matchups" -> {
                if (version < PLACEMENT_VERSION && row.hasNonNull("loserNextMatchup")) {
                    throw new IllegalArgumentException("A placement matchup requires backup schema 32");
                }
            }
            default -> { }
        }
        return row;
    }

    private static void requireBestPlace(int version, JsonNode value) {
        if (version < PLACEMENT_VERSION) {
            if (value != null && !(value.isInt() && value.intValue() == 1)) {
                throw new IllegalArgumentException("A placement round requires backup schema 32");
            }
        } else if (value == null || !value.isInt() || value.intValue() < 1) {
            throw new IllegalArgumentException("Invalid best place of a playoff round");
        }
    }
}
