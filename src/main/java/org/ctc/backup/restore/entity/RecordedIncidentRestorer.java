package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class RecordedIncidentRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO recorded_incidents (id,race_id,case_number,reporting_team_id,location,involved_drivers,"
            + "description,analysis,decision,decision_date,evidence_links,source_url,external_reference,created_at,updated_at) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    @Override public String tableName() { return "recorded_incidents"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            String team = nullable(row, "reportingTeam");
            String decided = nullable(row, "decisionDate");
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("race").asText()));
            ps.setInt(3, row.get("caseNumber").intValue());
            ps.setObject(4, team == null ? null : UUID.fromString(team));
            ps.setString(5, nullable(row, "location"));
            ps.setString(6, nullable(row, "involvedDrivers"));
            ps.setString(7, row.get("description").asText());
            ps.setString(8, nullable(row, "analysis"));
            ps.setString(9, nullable(row, "decision"));
            ps.setObject(10, decided == null ? null : LocalDate.parse(decided));
            ps.setString(11, nullable(row, "evidenceLinks"));
            ps.setString(12, nullable(row, "sourceUrl"));
            ps.setString(13, nullable(row, "externalReference"));
            ps.setObject(14, LocalDateTime.parse(row.get("createdAt").asText()));
            ps.setObject(15, LocalDateTime.parse(row.get("updatedAt").asText()));
        });
    }

    private static String nullable(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
