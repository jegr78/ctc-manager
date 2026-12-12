package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class InfoGraphicRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO info_graphics (id,season_id,sort_index,title_line1,title_line2,footer,bullets,slug,show_in_stream,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)";

    @Override public String tableName() { return "info_graphics"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("season").asText()));
            ps.setInt(3, row.get("sortIndex").intValue());
            ps.setString(4, row.get("titleLine1").asText());
            ps.setString(5, nullable(row, "titleLine2"));
            ps.setString(6, nullable(row, "footer"));
            ps.setString(7, row.get("bullets").asText());
            ps.setString(8, row.get("slug").asText());
            ps.setBoolean(9, row.get("showInStream").booleanValue());
            ps.setTimestamp(10, PickRestoreSupport.auditTime(row, "createdAt"));
            ps.setTimestamp(11, PickRestoreSupport.auditTime(row, "updatedAt"));
        });
    }

    private static String nullable(JsonNode row, String field) {
        var value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
