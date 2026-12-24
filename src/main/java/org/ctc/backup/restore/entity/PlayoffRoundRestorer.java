package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@link EntityRestorer} for {@link org.ctc.domain.model.PlayoffRound}.
 *
 * <p>V1 schema columns ({@code V1__initial_schema.sql}):
 * <ul>
 *   <li>{@code id} (UUID PK)</li>
 *   <li>{@code playoff_id} (UUID NOT NULL, FK)</li>
 *   <li>{@code label} (VARCHAR NOT NULL)</li>
 *   <li>{@code round_index} (INT NOT NULL)</li>
 *   <li>{@code best_of_legs} (INT NOT NULL DEFAULT 1)</li>
 *   <li>{@code best_place} (INT NOT NULL DEFAULT 1), V59; 1 in older backups</li>
 *   <li>{@code created_at} (TIMESTAMP)</li>
 *   <li>{@code updated_at} (TIMESTAMP)</li>
 * </ul>
 *
 * <p>Single-pass insert — regular FK ({@code playoff_id}). Bypasses
 * {@link org.ctc.domain.model.BaseEntity}'s {@code AuditingEntityListener}.
 */
@Slf4j
@Component
public class PlayoffRoundRestorer implements EntityRestorer {

    private static final String INSERT_SQL =
            "INSERT INTO playoff_rounds (id, playoff_id, label, round_index, best_of_legs, "
                    + "created_at, updated_at, best_place) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final int BATCH_SIZE = 500;

    @Override
    public String tableName() {
        return "playoff_rounds";
    }

    @Override
    public void restore(List<JsonNode> rows, JdbcTemplate jdbcTemplate) {
        if (rows.isEmpty()) {
            log.debug("PlayoffRoundRestorer: skipping batchUpdate — no rows");
            return;
        }
        jdbcTemplate.batchUpdate(INSERT_SQL, rows, BATCH_SIZE, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("playoff").asText()));
            ps.setString(3, row.get("label").asText());
            ps.setInt(4, row.get("roundIndex").asInt());
            ps.setInt(5, row.get("bestOfLegs").asInt());
            ps.setTimestamp(6, Timestamp.valueOf(LocalDateTime.parse(row.get("createdAt").asText())));
            ps.setTimestamp(7, Timestamp.valueOf(LocalDateTime.parse(row.get("updatedAt").asText())));
            ps.setInt(8, row.path("bestPlace").asInt(1));
        });
        log.debug("PlayoffRoundRestorer: inserted {} playoff_round rows", rows.size());
    }
}
