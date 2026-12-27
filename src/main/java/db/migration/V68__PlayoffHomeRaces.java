package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.regex.Pattern;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Puts team 2 at home in the races of existing playoff matchups that were added with an even number. */
public class V68__PlayoffHomeRaces extends BaseJavaMigration {

    private static final Pattern NUMBER = Pattern.compile("- (?:Race|Leg) (\\d{1,3})$");
    private static final Comparator<Leg> ADDED = Comparator.comparingInt(Leg::sortIndex)
            .thenComparing(Leg::start, Comparator.nullsLast(Comparator.<LocalDateTime>naturalOrder())).thenComparing(leg -> UUID.fromString(leg.race()));

    private record Leg(String race, String label, LocalDateTime start, int sortIndex, String season, String team1, String team2, String entry, boolean owned) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        align(context.getConnection());
    }

    /**
     * Also runs after a backup import, because an older archive has team 1 at home in every race. A race that keeps its team
     * never moves another race of its matchup.
     */
    public static void align(Connection connection) throws SQLException {
        var recorded = recordedRaces(connection);
        var pickingTeams = teamsWithPendingPicks(connection);
        var usedEntries = usedPoolEntries(connection);
        try (var update = connection.prepareStatement("UPDATE races SET home_team_id = ?, away_team_id = ? WHERE id = ?")) {
            for (var legs : legsByMatchup(connection)) {
                if (legs.stream().anyMatch(Leg::owned)) continue;
                for (var leg : evenRaces(legs)) {
                    String team2 = leg.season() + '/' + leg.team2();
                    if (recorded.contains(leg.race()) || pickingTeams.contains(team2)) continue;
                    if (leg.entry() != null && !usedEntries.add(team2 + '/' + leg.entry())) continue;
                    update.setString(1, leg.team2());
                    update.setString(2, leg.team1());
                    update.setString(3, leg.race());
                    update.executeUpdate();
                }
            }
        }
    }

    /** A race without its own number in the name of its matchday takes the first free one. */
    private static List<Leg> evenRaces(List<Leg> legs) {
        var taken = new HashSet<Integer>();
        var even = new ArrayList<Leg>();
        var unnamed = new ArrayList<Leg>();
        for (var leg : legs.stream().sorted(ADDED).toList()) {
            var number = NUMBER.matcher(leg.label());
            if (!number.find() || !taken.add(Integer.parseInt(number.group(1)))) unnamed.add(leg);
            else if (Integer.parseInt(number.group(1)) % 2 == 0) even.add(leg);
        }
        int next = 1;
        for (var leg : unnamed) {
            while (!taken.add(next)) next++;
            if (next % 2 == 0) even.add(leg);
        }
        return even;
    }

    /** Matchups with two teams; a race with a match or its own teams has its sides already. */
    private static List<List<Leg>> legsByMatchup(Connection connection) throws SQLException {
        var matchups = new LinkedHashMap<String, List<Leg>>();
        try (var select = connection.prepareStatement("""
                SELECT r.playoff_matchup_id, r.id, r.date_time, d.sort_index, p.season_id, pm.team1_id, pm.team2_id, r.car_pool_entry_id,
                       r.match_id, r.home_team_id, r.away_team_id, d.label
                FROM races r
                JOIN playoff_matchups pm ON pm.id = r.playoff_matchup_id
                JOIN matchdays d ON d.id = r.matchday_id
                JOIN season_phases p ON p.id = d.phase_id
                WHERE pm.team1_id IS NOT NULL AND pm.team2_id IS NOT NULL
                ORDER BY r.playoff_matchup_id""");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                boolean owned = rows.getString(9) != null || rows.getString(10) != null || rows.getString(11) != null;
                matchups.computeIfAbsent(rows.getString(1), id -> new ArrayList<>()).add(new Leg(rows.getString(2), rows.getString(12), rows.getObject(3, LocalDateTime.class),
                        rows.getInt(4), rows.getString(5), rows.getString(6), rows.getString(7), rows.getString(8), owned));
            }
        }
        return List.copyOf(matchups.values());
    }

    /** These rows name the home and away team of their race and are compared with it. */
    private static Set<String> recordedRaces(Connection connection) throws SQLException {
        try (var select = connection.prepareStatement("""
                SELECT race_id FROM matchday_picks UNION SELECT race_id FROM pick_publication_attempts UNION SELECT race_id FROM incident_reports
                UNION SELECT race_id FROM race_penalty_revisions UNION SELECT race_id FROM race_disqualification_revisions""")) {
            return keys(select);
        }
    }

    /** A pending pick reserves its track and car for the home races of the team, and a backup rejects a second use. */
    private static Set<String> teamsWithPendingPicks(Connection connection) throws SQLException {
        try (var select = connection.prepareStatement("SELECT season_id, team_id FROM matchday_picks WHERE state <> 'APPROVED'")) {
            return keys(select);
        }
    }

    /** A team uses a pool entry in one home race per season, and a backup rejects a second one. */
    private static Set<String> usedPoolEntries(Connection connection) throws SQLException {
        try (var select = connection.prepareStatement("""
                SELECT p.season_id, COALESCE(r.home_team_id, m.home_team_id, pm.team1_id), r.car_pool_entry_id
                FROM races r
                JOIN matchdays d ON d.id = r.matchday_id
                JOIN season_phases p ON p.id = d.phase_id
                LEFT JOIN matches m ON m.id = r.match_id
                LEFT JOIN playoff_matchups pm ON pm.id = r.playoff_matchup_id
                WHERE r.car_pool_entry_id IS NOT NULL""")) {
            return keys(select);
        }
    }

    /** The columns of each row, joined by a slash. */
    private static Set<String> keys(PreparedStatement select) throws SQLException {
        var keys = new HashSet<String>();
        try (var rows = select.executeQuery()) {
            int columns = rows.getMetaData().getColumnCount();
            while (rows.next()) {
                var key = new StringJoiner("/");
                for (int column = 1; column <= columns; column++) key.add(rows.getString(column));
                keys.add(key.toString());
            }
        }
        return keys;
    }
}
