package org.ctc.admin.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LiveMode;

/** Live positions of one leg; the fastest lap is one radio group across all rows, empty for none. */
@Getter
@Setter
public class LiveEntryForm {

    @NotNull @Min(0) private Integer revision;
    @NotNull private LiveMode mode;
    @Valid private List<Row> rows = new ArrayList<>();
    private UUID fastestLapDriverId;

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Row {
        @NotNull private UUID driverId;
        @Min(1) @Max(12) private Integer racePosition;
        @Min(1) @Max(12) private Integer qualiPosition;

        public Row(UUID driverId, Integer racePosition, Integer qualiPosition) {
            this.driverId = driverId;
            this.racePosition = racePosition;
            this.qualiPosition = qualiPosition;
        }
    }

    public List<LiveEntryRow> entries() {
        return rows.stream().map(row -> new LiveEntryRow(row.getDriverId(), row.getRacePosition(), row.getQualiPosition(),
                row.getDriverId() != null && row.getDriverId().equals(fastestLapDriverId))).toList();
    }
}
