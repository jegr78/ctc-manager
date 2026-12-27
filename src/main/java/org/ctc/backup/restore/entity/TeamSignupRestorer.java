package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class TeamSignupRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO team_signups (id,season_id,status,name,short_name,primary_color,secondary_color,accent_color,"
            + "logo_url,submitted_at,decided_at,internal_reason,season_team_id,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    @Override public String tableName() { return "team_signups"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("season").asText()));
            ps.setString(3, row.get("status").asText());
            ps.setString(4, row.get("name").asText());
            ps.setString(5, row.get("shortName").asText());
            ps.setString(6, nullable(row, "primaryColor"));
            ps.setString(7, nullable(row, "secondaryColor"));
            ps.setString(8, nullable(row, "accentColor"));
            ps.setString(9, nullable(row, "logoUrl"));
            ps.setTimestamp(10, PickRestoreSupport.instant(row, "submittedAt"));
            ps.setTimestamp(11, row.hasNonNull("decidedAt") ? PickRestoreSupport.instant(row, "decidedAt") : null);
            ps.setString(12, nullable(row, "internalReason"));
            String seasonTeam = nullable(row, "seasonTeam");
            ps.setObject(13, seasonTeam == null ? null : UUID.fromString(seasonTeam));
            ps.setTimestamp(14, PickRestoreSupport.auditTime(row, "createdAt"));
            ps.setTimestamp(15, PickRestoreSupport.auditTime(row, "updatedAt"));
        });
    }

    private static String nullable(JsonNode row, String field) {
        return row.hasNonNull(field) ? row.get(field).asText() : null;
    }
}
