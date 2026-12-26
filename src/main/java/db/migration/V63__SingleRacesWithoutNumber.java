package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.regex.Pattern;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Renames "Final - Race 1" to "Final" and shortens its tie-break reason where the matchup has and plans a single race. */
public class V63__SingleRacesWithoutNumber extends BaseJavaMigration {

    private static final Pattern NUMBERED = Pattern.compile("(.+) - Race \\d{1,3}");
    private static final Pattern REASON = Pattern.compile("Tie-break: winner of race \\d{1,3}");

    private record Single(String matchup, String matchday, String phase, String label, String reason, String history) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        shorten(context.getConnection());
    }

    /** Also runs after a backup import, because an older archive brings the numbers back. */
    public static void shorten(Connection connection) throws SQLException {
        var singles = singles(connection);
        var taken = new HashSet<String>();
        try (var select = connection.prepareStatement("SELECT phase_id, label FROM matchdays"); var rows = select.executeQuery()) {
            while (rows.next()) taken.add(rows.getString(1) + rows.getString(2));
        }
        try (var rename = connection.prepareStatement("UPDATE matchdays SET label = ? WHERE id = ?");
             var decision = connection.prepareStatement("UPDATE playoff_matchups SET decision_reason = ?, decision_history = ? WHERE id = ?")) {
            for (var single : singles) {
                var label = NUMBERED.matcher(single.label());
                if (label.matches() && taken.add(single.phase() + label.group(1))) {
                    rename.setString(1, label.group(1));
                    rename.setString(2, single.matchday());
                    rename.executeUpdate();
                }
                decision.setString(1, shortened(single.reason()));
                decision.setString(2, shortened(single.history()));
                decision.setString(3, single.matchup());
                decision.executeUpdate();
            }
        }
    }

    private static String shortened(String text) {
        return text == null ? null : REASON.matcher(text).replaceAll("Tie-break: winner of the race");
    }

    /** The only race of its matchup, on a matchday it shares with no other race, in a round that plans one race. */
    private static ArrayList<Single> singles(Connection connection) throws SQLException {
        var singles = new ArrayList<Single>();
        try (var select = connection.prepareStatement("""
                SELECT pm.id, d.id, d.phase_id, d.label, pm.decision_reason, pm.decision_history
                FROM playoff_matchups pm
                JOIN playoff_rounds pr ON pr.id = pm.round_id
                JOIN races r ON r.playoff_matchup_id = pm.id
                JOIN matchdays d ON d.id = r.matchday_id
                WHERE pr.best_of_legs = 1
                  AND (SELECT COUNT(*) FROM races own WHERE own.playoff_matchup_id = pm.id) = 1
                  AND (SELECT COUNT(*) FROM races other WHERE other.matchday_id = d.id) = 1
                ORDER BY d.phase_id, d.sort_index, d.id""");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                singles.add(new Single(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4), rows.getString(5), rows.getString(6)));
            }
        }
        return singles;
    }
}
