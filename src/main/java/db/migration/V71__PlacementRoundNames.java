package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Renames "Places 9-16" to "Places 9-13" where five teams play and its matchday "Places 9-12 2" to "Places 9-12 - Match 2". Names given
 * by hand stay.
 */
public class V71__PlacementRoundNames extends BaseJavaMigration {

    private static final Pattern RANGE = Pattern.compile("Places (\\d{1,3})-(\\d{1,3})");
    private static final Pattern FORMER_MATCHDAY = Pattern.compile("(Places \\d{1,3}-\\d{1,3}) (\\d{1,2})( - Race \\d{1,3})?");

    private record Matchup(String id, int position, String team1, String team2, boolean settled, boolean decided, String next, String loserNext) {
    }

    private record Round(String id, String playoff, String phase, String label, int index, int bestPlace, List<Matchup> matchups) {

        boolean isRange() {
            var range = RANGE.matcher(label);
            if (bestPlace == 1 || matchups.size() < 2 || !range.matches()) return false;
            int last = Integer.parseInt(range.group(2));
            return Integer.parseInt(range.group(1)) == bestPlace && last > bestPlace && last < bestPlace + 2 * matchups.size();
        }
    }

    private record Day(String id, String phase, String label, Set<String> matchups, int races, boolean matches) {
    }

    @Override
    public void migrate(Context context) throws Exception {
        rename(context.getConnection());
    }

    /** Also runs after a backup import, because an older archive brings the former names back. */
    public static void rename(Connection connection) throws SQLException {
        var rounds = rounds(connection);
        var names = new HashMap<String, String>();
        var labels = new LinkedHashMap<String, String>();
        for (var bracket : rounds.stream().collect(Collectors.groupingBy(Round::playoff)).values()) {
            var field = new Field(bracket);
            for (var round : bracket) {
                if (!round.isRange()) continue;
                String label = "Places " + round.bestPlace() + "-" + field.lastPlace(round);
                labels.put(round.id(), label);
                var matches = round.matchups().stream().filter(field::holdsMatch).toList();
                for (var matchup : round.matchups()) {
                    int number = matches.indexOf(matchup) + 1;
                    if (number == 0) continue;
                    names.put(key(round.phase(), round.label() + " " + (matchup.position() + 1)) + "/" + matchup.id(),
                            label + (matches.size() > 1 ? " - Match " + number : ""));
                }
            }
        }
        renameMatchdays(connection, names);
        try (var update = connection.prepareStatement("UPDATE playoff_rounds SET label = ? WHERE id = ?")) {
            for (var entry : labels.entrySet()) {
                update.setString(1, entry.getValue());
                update.setString(2, entry.getKey());
                update.executeUpdate();
            }
        }
    }

    /**
     * A matchday with the races of one matchup, or an empty one that a deleted race left, takes the name of the matchup. An empty
     * matchday that has this name takes the former one, any other keeps it.
     */
    private static void renameMatchdays(Connection connection, Map<String, String> names) throws SQLException {
        var days = days(connection);
        var holders = new HashMap<String, Day>();
        days.forEach(day -> holders.putIfAbsent(key(day.phase(), day.label()), day));
        try (var update = connection.prepareStatement("UPDATE matchdays SET label = ? WHERE id = ?")) {
            for (var day : days) {
                var former = FORMER_MATCHDAY.matcher(day.label());
                if (!former.matches() || day.matchups().size() > 1 || day.races() == 0 && day.matches()) continue;
                String matchday = key(day.phase(), former.group(1) + " " + former.group(2)) + "/";
                String name = names.entrySet().stream().filter(entry -> entry.getKey().startsWith(matchday))
                        .filter(entry -> day.races() == 0 || day.matchups().contains(entry.getKey().substring(matchday.length())))
                        .map(Map.Entry::getValue).findFirst().orElse(null);
                if (name == null) continue;
                String label = name + (former.group(3) == null ? "" : former.group(3));
                var holder = holders.putIfAbsent(key(day.phase(), label), day);
                if (holder != null) {
                    if (day.races() == 0 || holder.races() > 0 || holder.matches()) continue;
                    setLabel(update, holder, day.label());
                    holders.put(key(day.phase(), label), day);
                }
                setLabel(update, day, label);
            }
        }
    }

    private static void setLabel(PreparedStatement update, Day day, String label) throws SQLException {
        update.setString(1, label);
        update.setString(2, day.id());
        update.executeUpdate();
    }

    private static String key(String phase, String label) {
        return phase + label.strip().toLowerCase(Locale.ROOT);
    }

    private static List<Round> rounds(Connection connection) throws SQLException {
        var rounds = new LinkedHashMap<String, Round>();
        try (var select = connection.prepareStatement("""
                SELECT pr.id, pr.playoff_id, p.phase_id, pr.label, pr.round_index, pr.best_place, pm.id, pm.bracket_position, pm.team1_id,
                       pm.team2_id, pm.winner_id, pm.not_played, pm.next_matchup_id, pm.loser_next_matchup_id
                FROM playoff_rounds pr
                JOIN playoffs p ON p.id = pr.playoff_id
                JOIN playoff_matchups pm ON pm.round_id = pr.id
                ORDER BY pr.playoff_id, pr.round_index, pm.bracket_position""");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                String id = rows.getString(1);
                if (!rounds.containsKey(id)) {
                    rounds.put(id, new Round(id, rows.getString(2), rows.getString(3), rows.getString(4), rows.getInt(5), rows.getInt(6), new ArrayList<>()));
                }
                boolean decided = rows.getString(11) != null;
                rounds.get(id).matchups().add(new Matchup(rows.getString(7), rows.getInt(8), rows.getString(9), rows.getString(10),
                        decided || rows.getBoolean(12), decided, rows.getString(13), rows.getString(14)));
            }
        }
        return List.copyOf(rounds.values());
    }

    /** The matchdays of the brackets with the matchups of their races. */
    private static List<Day> days(Connection connection) throws SQLException {
        var days = new LinkedHashMap<String, Day>();
        try (var select = connection.prepareStatement("""
                SELECT d.id, d.phase_id, d.label, r.playoff_matchup_id,
                       (SELECT COUNT(*) FROM races own WHERE own.matchday_id = d.id),
                       (SELECT COUNT(*) FROM matches m WHERE m.matchday_id = d.id)
                FROM matchdays d
                LEFT JOIN races r ON r.matchday_id = d.id
                WHERE d.phase_id IN (SELECT phase_id FROM playoffs)
                ORDER BY d.phase_id, d.sort_index, d.id""");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                String id = rows.getString(1);
                if (!days.containsKey(id)) {
                    days.put(id, new Day(id, rows.getString(2), rows.getString(3), new HashSet<>(), rows.getInt(5), rows.getInt(6) > 0));
                }
                if (rows.getString(4) != null) days.get(id).matchups().add(rows.getString(4));
            }
        }
        return List.copyOf(days.values());
    }

    /** Which slots of a bracket get a team; open slots count until every matchup of the first round has both teams or is decided. */
    private static final class Field {

        private final Map<String, Round> roundOf = new HashMap<>();
        private final List<Matchup> matchups = new ArrayList<>();
        private final int firstIndex;
        private final boolean known;

        Field(List<Round> rounds) {
            for (var round : rounds) {
                matchups.addAll(round.matchups());
                round.matchups().forEach(matchup -> roundOf.put(matchup.id(), round));
            }
            var first = rounds.stream().min(Comparator.comparingInt(Round::index)).orElseThrow();
            firstIndex = first.index();
            known = first.matchups().stream().allMatch(matchup -> matchup.settled() || matchup.team1() != null && matchup.team2() != null);
        }

        boolean holdsMatch(Matchup matchup) {
            return !known || expected(matchup, true) && expected(matchup, false);
        }

        int lastPlace(Round round) {
            int slots = 2 * round.matchups().size();
            int teams = 0;
            for (var matchup : round.matchups()) {
                if (expected(matchup, true)) teams++;
                if (expected(matchup, false)) teams++;
            }
            return round.bestPlace() + (!known || teams < 2 ? slots : teams) - 1;
        }

        private boolean expected(Matchup matchup, boolean firstSlot) {
            if ((firstSlot ? matchup.team1() : matchup.team2()) != null) return true;
            if (roundOf.get(matchup.id()).index() == firstIndex) return !matchup.settled();
            for (var feeder : matchups) {
                boolean sendsLoser = matchup.id().equals(feeder.loserNext());
                if (feeder.position() % 2 == 0 != firstSlot || feeder.decided() || !sendsLoser && !matchup.id().equals(feeder.next())) continue;
                boolean first = expected(feeder, true);
                boolean second = expected(feeder, false);
                if (sendsLoser ? first && second : first || second) return true;
            }
            return false;
        }
    }
}
