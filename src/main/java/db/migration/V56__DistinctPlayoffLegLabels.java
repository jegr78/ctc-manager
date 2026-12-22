package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Adds the bracket position to automatic playoff leg labels that several matchdays of a phase share. */
public class V56__DistinctPlayoffLegLabels extends BaseJavaMigration {

    private record Leg(UUID matchday, String phase, String label, String roundLabel, int position) {
        String numbered(int number) {
            return roundLabel + ' ' + (position + 1) + LEG + number;
        }

        int number() {
            return Integer.parseInt(label.substring((roundLabel + LEG).length()));
        }
    }

    private static final String LEG = " - Leg ";

    @Override
    public void migrate(Context context) throws Exception {
        relabel(context.getConnection());
    }

    /** Also runs after a backup import, because an older archive brings the shared labels back. */
    public static void relabel(Connection connection) throws SQLException {
        var labels = labelCounts(connection);
        try (var update = connection.prepareStatement("UPDATE matchdays SET label = ? WHERE id = ?")) {
            for (var leg : automaticLegs(connection)) {
                var taken = labels.get(leg.phase());
                if (taken.get(leg.label()) < 2) continue;
                int number = leg.number();
                while (taken.containsKey(leg.numbered(number))) number++;
                taken.put(leg.numbered(number), 1);
                update.setString(1, leg.numbered(number));
                update.setObject(2, leg.matchday());
                update.addBatch();
            }
            update.executeBatch();
        }
    }

    private static Map<String, Map<String, Integer>> labelCounts(Connection connection) throws SQLException {
        var counts = new HashMap<String, Map<String, Integer>>();
        try (var select = connection.prepareStatement("SELECT phase_id, label FROM matchdays");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                counts.computeIfAbsent(rows.getString(1), phase -> new HashMap<>()).merge(rows.getString(2), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static List<Leg> automaticLegs(Connection connection) throws SQLException {
        var legs = new ArrayList<Leg>();
        try (var select = connection.prepareStatement("""
                SELECT d.id, d.phase_id, d.label, pr.label, MIN(pm.bracket_position)
                FROM matchdays d
                JOIN races r ON r.matchday_id = d.id
                JOIN playoff_matchups pm ON pm.id = r.playoff_matchup_id
                JOIN playoff_rounds pr ON pr.id = pm.round_id
                GROUP BY d.id, d.phase_id, d.label, d.sort_index, pr.label
                HAVING COUNT(DISTINCT pm.id) = 1
                ORDER BY d.phase_id, d.sort_index, d.id""");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                var leg = new Leg(rows.getObject(1, UUID.class), rows.getString(2), rows.getString(3), rows.getString(4), rows.getInt(5));
                if (leg.label().matches(Pattern.quote(leg.roundLabel() + LEG) + "\\d{1,3}")) legs.add(leg);
            }
        }
        return legs;
    }
}
