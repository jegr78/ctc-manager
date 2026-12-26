package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class PowerRankingRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO power_rankings (id,season_id,matchday_id,playoff_round_id,subtitle,team_order,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?)";

    @Override public String tableName() { return "power_rankings"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("season").asText()));
            ps.setObject(3, uuid(row, "matchday"));
            ps.setObject(4, uuid(row, "playoffRound"));
            ps.setString(5, nullable(row, "subtitle"));
            ps.setString(6, row.get("teamOrder").asText());
            ps.setTimestamp(7, PickRestoreSupport.auditTime(row, "createdAt"));
            ps.setTimestamp(8, PickRestoreSupport.auditTime(row, "updatedAt"));
        });
    }

    private static UUID uuid(JsonNode row, String field) {
        String value = nullable(row, field);
        return value == null ? null : UUID.fromString(value);
    }

    private static String nullable(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
