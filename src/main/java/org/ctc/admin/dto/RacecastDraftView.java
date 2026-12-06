package org.ctc.admin.dto;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.ctc.racecast.RacecastResultService;

public record RacecastDraftView(UUID draftId, UUID raceId, String reference, int revision, String receivedAt) {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Europe/Berlin"));

    public static RacecastDraftView of(RacecastResultService.OpenDraft draft) {
        return new RacecastDraftView(draft.draftId(), draft.raceId(), draft.reference(), draft.revision(),
                FORMAT.format(draft.receivedAt()));
    }
}
