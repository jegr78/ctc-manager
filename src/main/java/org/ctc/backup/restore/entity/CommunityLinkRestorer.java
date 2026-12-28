package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CommunityLinkRestorer implements EntityRestorer {
    private static final String SQL = "INSERT INTO community_links (id,name,url,sort_index,created_at,updated_at) VALUES (?,?,?,?,?,?)";

    @Override public String tableName() { return "community_links"; }

    @Override public void restore(List<JsonNode> rows, JdbcTemplate jdbc) {
        jdbc.batchUpdate(SQL, rows, 500, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setString(2, row.get("name").asText());
            ps.setString(3, row.get("url").asText());
            ps.setInt(4, row.get("sortIndex").intValue());
            ps.setObject(5, LocalDateTime.parse(row.get("createdAt").asText()));
            ps.setObject(6, LocalDateTime.parse(row.get("updatedAt").asText()));
        });
    }
}
