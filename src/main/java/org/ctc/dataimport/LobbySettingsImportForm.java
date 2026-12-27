package org.ctc.dataimport;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class LobbySettingsImportForm {

    private UUID seasonId;
    private String links;
    private List<Row> rows = new ArrayList<>();

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Row {
        private String spreadsheetId;
        private String tab;
        private String fingerprint;
        private UUID raceId;
    }

    List<LobbySettingsImportService.Selection> selections() {
        return rows.stream().map(row -> new LobbySettingsImportService.Selection(row.getSpreadsheetId(), row.getTab(),
                row.getFingerprint(), row.getRaceId())).toList();
    }
}
