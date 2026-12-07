package org.ctc.backup.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

/** Rewrites race starts of a current export into the London wall-clock time of schemas before 29. */
public final class LegacyRaceStarts {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RACES = "data/races.json";

    private LegacyRaceStarts() {
    }

    public static void asLondonWallTime(Map<String, byte[]> files) {
        if (!files.containsKey(RACES)) return;
        try {
            var rows = JSON.readTree(files.get(RACES));
            rows.forEach(row -> {
                var start = row.get("dateTime");
                if (start != null && !start.isNull()) {
                    var london = LocalDateTime.ofInstant(Instant.parse(start.asText()), ZoneId.of("Europe/London"));
                    ((ObjectNode) row).put("dateTime", london.toString());
                }
            });
            files.put(RACES, JSON.writeValueAsBytes(rows));
        } catch (IOException invalid) {
            throw new UncheckedIOException(invalid);
        }
    }
}
