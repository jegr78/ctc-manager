package org.ctc.admin.dto;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.ctc.racecast.model.RacecastKey;

public record RacecastKeyView(UUID id, String label, String created, String revoked) {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Europe/Berlin"));

    public static RacecastKeyView of(RacecastKey key) {
        return new RacecastKeyView(key.getId(), key.getLabel(), FORMAT.format(key.getCreatedAt()),
                key.getRevokedAt() == null ? null : FORMAT.format(key.getRevokedAt()));
    }

    public boolean active() {
        return revoked == null;
    }
}
