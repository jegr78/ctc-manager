package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveScoreService;
import org.ctc.live.LiveTelemetryMemory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prefills a leg's results editor from its live positions. */
@Service
@RequiredArgsConstructor
public class LiveResultPrefillService {

    private final LiveScoreService live;
    private final LiveEntryService entries;
    private final LiveTelemetryMemory telemetry;

    public record Prefill(List<RaceResultForm> rows, List<String> notes) {

        public Prefill {
            rows = List.copyOf(rows);
            notes = List.copyOf(notes);
        }
    }

    /** Empty when the leg has neither stored manual state nor a telemetry snapshot. */
    @Transactional(readOnly = true)
    public Optional<Prefill> prefill(UUID raceId, List<RaceResultForm> editorRows) {
        if (entries.stored(raceId).isEmpty() && telemetry.snapshot(raceId).isEmpty()) return Optional.empty();
        var rows = new ArrayList<>(editorRows);
        var byDriver = rows.stream().filter(row -> row.getDriverId() != null)
                .collect(Collectors.toMap(RaceResultForm::getDriverId, Function.identity(), (first, second) -> first));
        var notes = new ArrayList<String>();
        for (var liveRow : live.leg(raceId).rows()) {
            var row = byDriver.get(liveRow.driverId());
            if (row == null) {
                row = new RaceResultForm();
                row.setDriverId(liveRow.driverId());
                row.setDriverPsnId(liveRow.psnId());
                row.setTeamShortName(liveRow.teamShortName());
                rows.add(row);
            }
            row.setQualiPosition(liveRow.qualiPosition() == null ? 0 : liveRow.qualiPosition());
            if (liveRow.position() == null) {
                row.setPosition(0);
                row.setFastestLap(false);
                notes.add("%s has no live position.".formatted(liveRow.psnId()));
            } else {
                row.setPosition(liveRow.position());
                row.setFastestLap(liveRow.fastestLap());
            }
        }
        return Optional.of(new Prefill(rows, notes));
    }
}
