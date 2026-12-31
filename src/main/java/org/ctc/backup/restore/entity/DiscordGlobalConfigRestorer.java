package org.ctc.backup.restore.entity;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.backup.exception.BackupArchiveException.Reason;
import org.ctc.backup.restore.EntityRestorer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;


@Slf4j
@Component
public class DiscordGlobalConfigRestorer implements EntityRestorer {

    private static final String INSERT_SQL =
            "INSERT INTO discord_global_config (id, guild_id, announcement_webhook_url, "
          + "race_results_forum_channel_id, standings_forum_channel_id, "
          + "race_results_forum_webhook_url, standings_forum_webhook_url, vs_emoji_name, "
          + "bot_application_id, current_match_category_id, matchday_pairings_template, "
          + "created_at, updated_at, stewards_channel_id, incident_staff_role_ids, stewards_forum_tag_ids, "
          + "info_graphics_webhook_url, signup_channel_id, team_manager_role_id) "
          + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    @Override
    public String tableName() {
        return "discord_global_config";
    }

    @Override
    public void restore(List<JsonNode> rows, JdbcTemplate jdbcTemplate) {
        jdbcTemplate.batchUpdate(INSERT_SQL, rows, 500, (ps, row) -> {
            ps.setLong(1, row.get("id").asLong());
            ps.setString(2, requireText(row, "guildId"));
            ps.setString(3, requireText(row, "announcementWebhookUrl"));
            ps.setString(4, requireText(row, "raceResultsForumChannelId"));
            ps.setString(5, requireText(row, "standingsForumChannelId"));
            setNullableString(ps, 6, row, "raceResultsForumWebhookUrl");
            setNullableString(ps, 7, row, "standingsForumWebhookUrl");
            ps.setString(8, requireText(row, "vsEmojiName"));
            setNullableString(ps, 9, row, "botApplicationId");
            ps.setString(10, requireText(row, "currentMatchCategoryId"));
            setNullableString(ps, 11, row, "matchdayPairingsTemplate");
            ps.setObject(12, LocalDateTime.parse(requireText(row, "createdAt")));
            ps.setObject(13, LocalDateTime.parse(requireText(row, "updatedAt")));
            ps.setString(14, row.path("stewardsChannelId").asText(""));
            ps.setString(15, row.path("incidentStaffRoleIds").asText(""));
            ps.setString(16, row.path("stewardsForumTagIds").asText(""));
            setNullableString(ps, 17, row, "infoGraphicsWebhookUrl");
            setNullableString(ps, 18, row, "signupChannelId");
            setNullableString(ps, 19, row, "teamManagerRoleId");
        });
        log.debug("DiscordGlobalConfigRestorer: restored {} rows", rows.size());
    }

    private static String requireText(JsonNode row, String field) {
        JsonNode n = row.get(field);
        if (n == null || n.isNull()) {
            throw new BackupArchiveException(Reason.MANIFEST_INVALID,
                    "missing required column '" + field + "' in discord_global_config row");
        }
        return n.asText();
    }

    private static void setNullableString(PreparedStatement ps, int idx, JsonNode row, String field)
            throws SQLException {
        JsonNode n = row.get(field);
        if (n == null || n.isNull()) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, n.asText());
        }
    }
}
