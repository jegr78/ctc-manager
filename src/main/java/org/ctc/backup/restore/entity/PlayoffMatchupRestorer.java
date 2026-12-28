package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 2-pass {@link EntityRestorer} for {@link org.ctc.domain.model.PlayoffMatchup}.
 *
 * <p>{@code next_matchup_id} is a self-FK
 * ({@code V1__initial_schema.sql}:
 * {@code CONSTRAINT fk_pm_next FOREIGN KEY (next_matchup_id) REFERENCES playoff_matchups(id)})
 * — structurally identical to {@code Team.parent_team_id}. The 2-pass NULL-then-UPDATE
 * treatment applied to {@link TeamRestorer} is applied here too.
 *
 * <p>Pass-1 INSERT writes every matchup with {@code next_matchup_id = NULL} (hard-coded in the
 * VALUES clause). Pass-2 UPDATE fills {@code next_matchup_id} for matchups whose source JSON
 * had a non-null {@code nextMatchup} reference.
 *
 * <p>V1 schema columns ({@code V1__initial_schema.sql}):
 * <ul>
 *   <li>{@code id} (UUID PK)</li>
 *   <li>{@code round_id} (UUID NOT NULL, FK)</li>
 *   <li>{@code bracket_position} (INT NOT NULL)</li>
 *   <li>{@code team1_id} (UUID, nullable FK)</li>
 *   <li>{@code team2_id} (UUID, nullable FK)</li>
 *   <li>{@code winner_id} (UUID, nullable FK)</li>
 *   <li>{@code next_matchup_id} (UUID, nullable self-FK)</li>
 *   <li>{@code loser_next_matchup_id} (UUID, nullable self-FK), V59, handled like {@code next_matchup_id}</li>
 *   <li>{@code home_score} (INT, nullable)</li>
 *   <li>{@code away_score} (INT, nullable)</li>
 *   <li>{@code decision_reason} (VARCHAR(500), nullable) and {@code decision_history} (TEXT, nullable), V19</li>
 *   <li>{@code bye} (BOOLEAN NOT NULL) and {@code walkover_team_id} (UUID, nullable FK), V20; absent in older
 *   backups, which restore as {@code false} and {@code NULL}</li>
 *   <li>{@code created_at}, {@code updated_at} (TIMESTAMP)</li>
 * </ul>
 *
 * <p>Nullable team FKs use a local {@code setNullableUuid} helper (no shared utility class).
 *
 * <p>Bypasses {@link org.ctc.domain.model.BaseEntity}'s {@code AuditingEntityListener}.
 */
@Slf4j
@Component
public class PlayoffMatchupRestorer implements EntityRestorer {

    /**
     * Pass-1 INSERT with {@code next_matchup_id} hard-coded {@code NULL}.
     */
    private static final String INSERT_SQL_PASS1 =
            "INSERT INTO playoff_matchups (id, round_id, team1_id, team2_id, winner_id, "
                    + "next_matchup_id, bracket_position, home_score, away_score, decision_reason, "
                    + "decision_history, bye, walkover_team_id, created_at, updated_at, pick_deadline_override, pick_window_version, "
                    + "decided_by_tie_break, not_played, manual_team2_home, stream_link, streamer) "
                    + "VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /**
     * Pass-2 UPDATE binds {@code next_matchup_id} and {@code loser_next_matchup_id} from the JSON, scoped by {@code id}.
     */
    private static final String UPDATE_SQL_PASS2 =
            "UPDATE playoff_matchups SET next_matchup_id = ?, loser_next_matchup_id = ? WHERE id = ?";

    private static final int BATCH_SIZE = 500;

    @Override
    public String tableName() {
        return "playoff_matchups";
    }

    @Override
    public void restore(List<JsonNode> rows, JdbcTemplate jdbcTemplate) {
        if (rows.isEmpty()) {
            log.debug("PlayoffMatchupRestorer: skipping batchUpdate — no rows");
            return;
        }

        // Pass 1: INSERT every row with next_matchup_id = NULL
        jdbcTemplate.batchUpdate(INSERT_SQL_PASS1, rows, BATCH_SIZE, (ps, row) -> {
            ps.setObject(1, UUID.fromString(row.get("id").asText()));
            ps.setObject(2, UUID.fromString(row.get("round").asText()));
            setNullableUuid(ps, 3, row, "team1");
            setNullableUuid(ps, 4, row, "team2");
            setNullableUuid(ps, 5, row, "winner");
            ps.setInt(6, row.get("bracketPosition").asInt());
            setNullableInt(ps, 7, row, "homeScore");
            setNullableInt(ps, 8, row, "awayScore");
            setNullableString(ps, 9, row, "decisionReason");
            setNullableString(ps, 10, row, "decisionHistory");
            ps.setBoolean(11, row.path("bye").asBoolean(false));
            setNullableUuid(ps, 12, row, "walkoverTeam");
            ps.setObject(13, LocalDateTime.parse(row.get("createdAt").asText()));
            ps.setObject(14, LocalDateTime.parse(row.get("updatedAt").asText()));
            if (row.hasNonNull("pickDeadlineOverride")) ps.setObject(15, LocalDateTime.parse(row.get("pickDeadlineOverride").asText()));
            else ps.setNull(15, Types.TIMESTAMP);
            ps.setLong(16, row.path("pickWindowVersion").asLong(0));
            ps.setBoolean(17, row.path("decidedByTieBreak").asBoolean(false));
            ps.setBoolean(18, row.path("notPlayed").asBoolean(false));
            if (row.hasNonNull("manualTeam2Home")) ps.setBoolean(19, row.get("manualTeam2Home").asBoolean());
            else ps.setNull(19, Types.BOOLEAN);
            setNullableString(ps, 20, row, "streamLink");
            setNullableString(ps, 21, row, "streamer");
        });
        log.debug("PlayoffMatchupRestorer: rows={}", rows.size());
    }

    @Override
    public List<String> selfReferenceFields() {
        return List.of("nextMatchup", "loserNextMatchup");
    }

    @Override
    public void restoreSelfReferences(List<JsonNode> rows, JdbcTemplate jdbcTemplate) {
        List<JsonNode> referencing = rows.stream().filter(row -> selfReferenceFields().stream().anyMatch(row::hasNonNull)).toList();
        if (referencing.isEmpty()) return;
        jdbcTemplate.batchUpdate(UPDATE_SQL_PASS2, referencing, BATCH_SIZE, (ps, row) -> {
            setNullableUuid(ps, 1, row, "nextMatchup");
            setNullableUuid(ps, 2, row, "loserNextMatchup");
            ps.setObject(3, UUID.fromString(row.get("id").asText()));
        });
        log.debug("PlayoffMatchupRestorer: self references={}", referencing.size());
    }

    /**
     * Binds a nullable UUID column from a JSON field that may be missing or explicitly
     * {@code null}.
     */
    private static void setNullableUuid(PreparedStatement ps, int idx, JsonNode row, String field)
            throws SQLException {
        JsonNode value = row.get(field);
        if (value == null || value.isNull()) {
            ps.setNull(idx, Types.OTHER);
        } else {
            ps.setObject(idx, UUID.fromString(value.asText()));
        }
    }

    /** Older backups carry no decision fields; they restore as {@code NULL}. */
    private static void setNullableString(PreparedStatement ps, int idx, JsonNode row, String field)
            throws SQLException {
        JsonNode value = row.get(field);
        if (value == null || value.isNull()) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value.asText());
        }
    }

    private static void setNullableInt(PreparedStatement ps, int idx, JsonNode row, String field)
            throws SQLException {
        JsonNode value = row.get(field);
        if (value == null || value.isNull()) {
            ps.setNull(idx, Types.INTEGER);
        } else {
            ps.setInt(idx, value.asInt());
        }
    }
}
