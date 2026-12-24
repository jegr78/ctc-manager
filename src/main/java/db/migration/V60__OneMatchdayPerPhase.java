package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Merges the matchdays that the groups of a phase kept under one label. A further matchday with picks, posts or
 * recorded history keeps its identity and its group, and Swiss phases keep one matchday per group.
 */
public class V60__OneMatchdayPerPhase extends BaseJavaMigration {

    private static final String SAME_PAIRING = """
            SELECT COUNT(*) FROM matches a JOIN matches b
            ON a.home_team_id = b.home_team_id AND (a.away_team_id = b.away_team_id OR a.away_team_id IS NULL AND b.away_team_id IS NULL)
            OR a.home_team_id = b.away_team_id AND a.away_team_id = b.home_team_id
            WHERE a.matchday_id = ? AND b.matchday_id = ?""";

    private static final String DRIVER_FOR_TWO_TEAMS = """
            SELECT COUNT(*) FROM race_lineups a
            JOIN races ra ON ra.id = a.race_id
            JOIN teams ta ON ta.id = a.team_id
            JOIN race_lineups b ON b.driver_id = a.driver_id AND b.team_id <> a.team_id
            JOIN races rb ON rb.id = b.race_id
            JOIN teams tb ON tb.id = b.team_id
            WHERE ra.matchday_id = ? AND rb.matchday_id = ?
            AND COALESCE(ta.parent_team_id, ta.id) = COALESCE(tb.parent_team_id, tb.id)""";

    @Override
    public void migrate(Context context) throws Exception {
        merge(context.getConnection());
    }

    /** Also runs after a backup import, because an older archive brings the matchdays per group back. */
    public static void merge(Connection connection) throws SQLException {
        var bound = matchdaysWithHistory(connection);
        for (var sameLabel : matchdaysByLabel(connection).values()) {
            var target = sameLabel.stream().filter(bound::contains).findFirst().orElse(sameLabel.getFirst());
            for (var matchday : sameLabel) {
                if (matchday.equals(target) || bound.contains(matchday) || conflicts(connection, SAME_PAIRING, target, matchday)
                        || conflicts(connection, DRIVER_FOR_TWO_TEAMS, target, matchday)) {
                    continue;
                }
                update(connection, "UPDATE matches SET matchday_id = ? WHERE matchday_id = ?", target, matchday);
                update(connection, "UPDATE races SET matchday_id = ? WHERE matchday_id = ?", target, matchday);
                lowerSortIndex(connection, target, matchday);
                update(connection, "DELETE FROM matchdays WHERE id = ?", matchday);
            }
            update(connection, "UPDATE matchdays SET group_id = NULL WHERE id = ?", target);
        }
    }

    private static void lowerSortIndex(Connection connection, String target, String merged) throws SQLException {
        int index = Math.min(sortIndex(connection, target), sortIndex(connection, merged));
        try (var update = connection.prepareStatement("UPDATE matchdays SET sort_index = ? WHERE id = ?")) {
            update.setInt(1, index);
            update.setString(2, target);
            update.executeUpdate();
        }
    }

    private static int sortIndex(Connection connection, String matchday) throws SQLException {
        try (var select = connection.prepareStatement("SELECT sort_index FROM matchdays WHERE id = ?")) {
            select.setString(1, matchday);
            try (var rows = select.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private static Map<String, List<String>> matchdaysByLabel(Connection connection) throws SQLException {
        var days = new LinkedHashMap<String, List<String>>();
        try (var select = connection.prepareStatement("""
                SELECT d.id, d.phase_id, d.label
                FROM matchdays d
                JOIN season_phases p ON p.id = d.phase_id
                WHERE p.layout = 'GROUPS' AND p.format <> 'SWISS'
                ORDER BY d.phase_id, d.sort_index, d.id""");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                days.computeIfAbsent(rows.getString(2) + ' ' + rows.getString(3).strip().toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                        .add(rows.getString(1));
            }
        }
        return days;
    }

    private static boolean conflicts(Connection connection, String sql, String first, String second) throws SQLException {
        try (var select = connection.prepareStatement(sql)) {
            select.setString(1, first);
            select.setString(2, second);
            try (var rows = select.executeQuery()) {
                rows.next();
                return rows.getInt(1) > 0;
            }
        }
    }

    private static Set<String> matchdaysWithHistory(Connection connection) throws SQLException {
        var days = new HashSet<String>();
        days.addAll(ids(connection, "SELECT matchday_id FROM discord_post WHERE matchday_id IS NOT NULL"));
        days.addAll(ids(connection, "SELECT matchday_id FROM race_penalty_revisions"));
        days.addAll(ids(connection, "SELECT matchday_id FROM race_disqualification_revisions"));
        days.addAll(ids(connection, "SELECT original_matchday_id FROM matchday_picks"));
        days.addAll(ids(connection, "SELECT original_matchday_id FROM incident_reports"));
        days.addAll(ids(connection, "SELECT original_matchday_id FROM pick_publication_attempts"));
        days.addAll(ids(connection, "SELECT id FROM matchdays WHERE picks_open = TRUE "
                + "OR pick_deadline IS NOT NULL OR scheduled_weekend IS NOT NULL"));
        return days;
    }

    private static Set<String> ids(Connection connection, String sql) throws SQLException {
        var ids = new HashSet<String>();
        try (var select = connection.prepareStatement(sql); var rows = select.executeQuery()) {
            while (rows.next()) ids.add(rows.getString(1));
        }
        return ids;
    }

    private static void update(Connection connection, String sql, String... values) throws SQLException {
        try (var update = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) update.setString(i + 1, values[i]);
            update.executeUpdate();
        }
    }
}
