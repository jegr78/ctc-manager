package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class TeamSignupPersonRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO team_signup_people (id,signup_id,role,sort_index,name,discord_name,discord_user_id,created_at,updated_at) "
            + "VALUES (?,?,?,?,?,?,?,?,?)";

    @Override public String tableName() { return "team_signup_people"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("signup").asText()));
            ps.setString(3, row.get("role").asText());
            ps.setInt(4, row.get("sortIndex").asInt());
            ps.setString(5, row.get("name").asText());
            ps.setString(6, nullable(row, "discordName"));
            ps.setString(7, nullable(row, "discordUserId"));
            ps.setTimestamp(8, PickRestoreSupport.auditTime(row, "createdAt"));
            ps.setTimestamp(9, PickRestoreSupport.auditTime(row, "updatedAt"));
        });
    }

    private static String nullable(JsonNode row, String field) {
        return row.hasNonNull(field) ? row.get(field).asText() : null;
    }
}
