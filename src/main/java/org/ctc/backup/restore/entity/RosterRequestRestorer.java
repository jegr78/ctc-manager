package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class RosterRequestRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO roster_requests (id,season_id,team_id,kind,driver_id,psn_id,display_name,batch_id,position,"
            + "channel_id,submitted_by,submitted_at,status,decided_by,decided_at,reason,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    @Override public String tableName() { return "roster_requests"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("season").asText()));
            ps.setObject(3, UUID.fromString(row.get("team").asText()));
            ps.setString(4, row.get("kind").asText());
            String driver = nullable(row, "driver");
            ps.setObject(5, driver == null ? null : UUID.fromString(driver));
            ps.setString(6, nullable(row, "psnId"));
            ps.setString(7, nullable(row, "displayName"));
            ps.setObject(8, UUID.fromString(row.get("batchId").asText()));
            ps.setInt(9, row.get("position").intValue());
            ps.setString(10, row.get("channelId").asText());
            ps.setString(11, row.get("submittedBy").asText());
            ps.setObject(12, PickRestoreSupport.instant(row, "submittedAt"));
            ps.setString(13, row.get("status").asText());
            ps.setString(14, nullable(row, "decidedBy"));
            ps.setObject(15, row.hasNonNull("decidedAt") ? PickRestoreSupport.instant(row, "decidedAt") : null);
            ps.setString(16, nullable(row, "reason"));
            ps.setObject(17, PickRestoreSupport.auditTime(row, "createdAt"));
            ps.setObject(18, PickRestoreSupport.auditTime(row, "updatedAt"));
        });
    }

    private static String nullable(JsonNode row, String field) {
        return row.hasNonNull(field) ? row.get(field).asText() : null;
    }
}
