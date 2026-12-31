package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Restores rows into the {@code season_drivers} table from the
 * {@code data/season-drivers.json} array in a backup ZIP. The three references arrive as bare
 * UUID strings.
 */
@Slf4j
@Component
public class SeasonDriverRestorer implements EntityRestorer {

    private static final String INSERT_SQL =
            "INSERT INTO season_drivers (id, season_id, driver_id, team_id, created_at, updated_at, in_roster) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)";

    @Override
    public String tableName() {
        return "season_drivers";
    }

    @Override
    public void restore(List<JsonNode> rows, JdbcTemplate jdbcTemplate) {
        jdbcTemplate.batchUpdate(INSERT_SQL, rows, 500,
                (ps, row) -> {
                    ps.setObject(1, UUID.fromString(row.get("id").asText()));
                    ps.setObject(2, UUID.fromString(row.get("season").asText()));
                    ps.setObject(3, UUID.fromString(row.get("driver").asText()));
                    ps.setObject(4, UUID.fromString(row.get("team").asText()));
                    ps.setObject(5, LocalDateTime.parse(row.get("createdAt").asText()));
                    ps.setObject(6, LocalDateTime.parse(row.get("updatedAt").asText()));
                    ps.setBoolean(7, row.get("inRoster").booleanValue());
                });
        log.debug("SeasonDriverRestorer: restored {} rows", rows.size());
    }
}
