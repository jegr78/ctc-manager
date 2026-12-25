package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.regex.Pattern;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Renames "Final - Leg 1" to "Final - Race 1" on the matchdays of a bracket and in stored tie-break reasons. */
public class V62__RacesInsteadOfLegs extends BaseJavaMigration {

    private static final Pattern LEG = Pattern.compile("(.*) - Leg (\\d{1,3})");

    private record Day(String id, String phase, String label) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        rename(context.getConnection());
    }

    /** Also runs after a backup import, because an older archive brings the former names back. */
    public static void rename(Connection connection) throws SQLException {
        var days = new ArrayList<Day>();
        var taken = new HashSet<String>();
        try (var select = connection.prepareStatement(
                "SELECT id, phase_id, label FROM matchdays WHERE phase_id IN (SELECT phase_id FROM playoffs)");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                days.add(new Day(rows.getString(1), rows.getString(2), rows.getString(3)));
                taken.add(rows.getString(2) + rows.getString(3));
            }
        }
        try (var update = connection.prepareStatement("UPDATE matchdays SET label = ? WHERE id = ?")) {
            for (var day : days) {
                var leg = LEG.matcher(day.label());
                if (!leg.matches()) continue;
                String label = leg.group(1) + " - Race " + leg.group(2);
                if (taken.contains(day.phase() + label)) continue;
                update.setString(1, label);
                update.setString(2, day.id());
                update.addBatch();
            }
            update.executeBatch();
        }
        try (var update = connection.prepareStatement("""
                UPDATE playoff_matchups
                SET decision_reason = REPLACE(decision_reason, 'Tie-break: race winner of leg ', 'Tie-break: winner of race ')
                WHERE decision_reason LIKE 'Tie-break: race winner of leg %'""")) {
            update.executeUpdate();
        }
        try (var update = connection.prepareStatement("""
                UPDATE playoff_matchups
                SET decision_history = REPLACE(decision_history, ', reason: Tie-break: race winner of leg ', ', reason: Tie-break: winner of race ')
                WHERE decision_history LIKE '%, reason: Tie-break: race winner of leg %'""")) {
            update.executeUpdate();
        }
    }
}
