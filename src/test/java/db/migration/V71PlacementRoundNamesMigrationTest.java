package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V71PlacementRoundNamesMigrationTest {

    @Test
    void givenPlacementBracketsWithFormerNames_whenMigrating_thenRangesAndMatchdaysFollowTheTeams() throws Exception {
        verifyMigration("jdbc:h2:mem:v71-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("69").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var teams = new ArrayList<UUID>();
            for (int i = 1; i <= 8; i++) {
                var team = UUID.randomUUID();
                teams.add(team);
                sql.execute("insert into teams(id,name,short_name) values('" + team + "','Test V71 " + i + "','T-V" + i + "')");
            }
            var five = bracket(sql, 1, 9, teams.subList(0, 5));
            var hidden = day(sql, five.phase(), "Places 9-12 1", 90);
            race(sql, five.beaten().getFirst(), hidden);
            race(sql, five.first().get(1), day(sql, five.phase(), "Places 9-16 2 - Race 1", 1));
            race(sql, five.first().get(1), day(sql, five.phase(), "Test Night Race", 2));
            race(sql, five.second().get(0), day(sql, five.phase(), "Places 9-12 1 - Race 2", 3));
            day(sql, five.phase(), "Places 9-12 2", 4);
            race(sql, five.second().get(1), day(sql, five.phase(), "Places 9-12 2 - Race 1", 5));
            var shared = day(sql, five.phase(), "Places 9-12 2 - Race 2", 6);
            race(sql, five.second().get(1), shared);
            race(sql, five.second().get(1), shared);
            var open = bracket(sql, 2, 5, List.of());
            race(sql, open.first().get(3), day(sql, open.phase(), "Places 5-12 4", 7));
            race(sql, open.first().get(2), day(sql, open.phase(), "Places 5-12 3", 8));
            day(sql, open.phase(), "places 5-12 - match 3", 9);
            var twoMatchups = day(sql, five.phase(), "Places 9-12 1 - Race 3", 10);
            race(sql, five.second().get(0), twoMatchups);
            race(sql, five.second().get(1), twoMatchups);
            race(sql, open.first().get(1), day(sql, open.phase(), "Places 5-12 2", 11));
            race(sql, open.first().get(1), day(sql, open.phase(), "places 5-12 - match 2", 12));
            fourTeamsWithTwoRacesEach(sql, teams.subList(0, 4));
            playoffWithDecidedSemifinals(sql, teams);
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("71").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertNames(connection);
            V71__PlacementRoundNames.rename(connection);
            assertNames(connection);
        }
    }

    private static void assertNames(Connection connection) throws SQLException {
        assertThat(column(connection, "SELECT label FROM matchdays ORDER BY sort_index"))
                .as("a name given by hand, races of two matchups on one day and a name taken by a race stay, an empty day swaps its name")
                .containsExactly("Places 9-13 - Race 1", "Test Night Race", "Places 9-12 - Match 1 - Race 2", "Places 9-12 - Match 2",
                        "Places 9-12 - Match 2 - Race 1", "Places 9-12 - Match 2 - Race 2", "Places 5-12 - Match 4", "Places 5-12 - Match 3",
                        "Places 5-12 3", "Places 9-12 1 - Race 3", "Places 5-12 2", "places 5-12 - match 2",
                        "Places 5-8 - Match 1 - Race 1", "Places 5-8 - Match 1 - Race 2", "Places 5-8 - Match 2 - Race 1", "Places 5-8 - Match 2 - Race 2",
                        "5th Place Match", "Quarterfinal 2", "Semifinal 1", "Places 5-8 - Match 1", "Places 5-8 - Match 2", "7th Place Match", "Places 9-12 1");
        assertThat(column(connection, "SELECT label FROM playoff_rounds" + ofSeason(1)))
                .containsExactly("Places 9-13", "Places 9-12", "Places 13-16");
        assertThat(column(connection, "SELECT label FROM playoff_rounds" + ofSeason(3)))
                .containsExactly("Places 5-8", "5th Place Match", "7th Place Match");
        assertThat(column(connection, "SELECT label FROM playoff_rounds" + ofSeason(4)))
                .containsExactly("Quarterfinal", "Semifinal", "Final", "3rd Place Match", "Places 5-8", "5th Place Match", "7th Place Match");
        assertThat(column(connection, "SELECT label FROM playoff_rounds" + ofSeason(2)))
                .as("nobody is seated yet").containsExactly("Places 5-12", "Places 5-8", "Places 9-12");
    }

    private static void fourTeamsWithTwoRacesEach(Statement sql, List<UUID> teams) throws SQLException {
        var ids = playoff(sql, 3);
        var fifth = round(sql, ids.playoff(), "5th Place Match", 1, 5, 1, List.of(), List.of());
        var seventh = round(sql, ids.playoff(), "7th Place Match", 2, 7, 1, List.of(), List.of());
        var opening = round(sql, ids.playoff(), "Places 5-8", 0, 5, 2, fifth, seventh);
        for (int position = 0; position < 2; position++) {
            decide(sql, opening.get(position), teams.get(position), teams.get(3 - position));
            for (int race = 1; race <= 2; race++) {
                race(sql, opening.get(position), day(sql, ids.phase(), "Places 5-8 " + (position + 1) + " - Race " + race, 12 + 2 * position + race));
            }
        }
        decide(sql, fifth.getFirst(), teams.get(0), teams.get(1));
        race(sql, fifth.getFirst(), day(sql, ids.phase(), "5th Place Match", 17));
    }

    private static void playoffWithDecidedSemifinals(Statement sql, List<UUID> teams) throws SQLException {
        var ids = playoff(sql, 4);
        var finale = round(sql, ids.playoff(), "Final", 2, 1, 1, List.of(), List.of());
        var third = round(sql, ids.playoff(), "3rd Place Match", 3, 3, 1, List.of(), List.of());
        var semifinals = round(sql, ids.playoff(), "Semifinal", 1, 1, 2, finale, third);
        var fifth = round(sql, ids.playoff(), "5th Place Match", 5, 5, 1, List.of(), List.of());
        var seventh = round(sql, ids.playoff(), "7th Place Match", 6, 7, 1, List.of(), List.of());
        var beaten = round(sql, ids.playoff(), "Places 5-8", 4, 5, 2, fifth, seventh);
        var quarterfinals = round(sql, ids.playoff(), "Quarterfinal", 0, 1, 4, semifinals, beaten);
        for (int position = 0; position < 4; position++) decide(sql, quarterfinals.get(position), teams.get(position), teams.get(7 - position));
        for (int position = 0; position < 2; position++) {
            decide(sql, semifinals.get(position), teams.get(2 * position), teams.get(2 * position + 1));
            decide(sql, beaten.get(position), teams.get(7 - 2 * position), teams.get(6 - 2 * position));
            race(sql, beaten.get(position), day(sql, ids.phase(), "Places 5-8 " + (position + 1), 20 + position));
        }
        race(sql, quarterfinals.get(1), day(sql, ids.phase(), "Quarterfinal 2", 18));
        race(sql, semifinals.get(0), day(sql, ids.phase(), "Semifinal 1", 19));
        race(sql, seventh.getFirst(), day(sql, ids.phase(), "7th Place Match", 22));
    }

    private static void decide(Statement sql, UUID matchup, UUID winner, UUID loser) throws SQLException {
        sql.execute("update playoff_matchups set team1_id='" + winner + "',team2_id='" + loser + "',winner_id='" + winner + "' where id='" + matchup + "'");
    }

    private static String ofSeason(int number) {
        return " WHERE playoff_id IN (SELECT pl.id FROM playoffs pl JOIN season_phases sp ON sp.id = pl.phase_id JOIN seasons s ON s.id = sp.season_id"
                + " WHERE s.season_number = " + number + ") ORDER BY round_index";
    }

    private record Bracket(UUID phase, List<UUID> first, List<UUID> second, List<UUID> beaten) {
    }

    /** Eight slots with the second matchup as the first full one; the other teams have a bye. */
    private static Bracket bracket(Statement sql, int season, int bestPlace, List<UUID> teams) throws SQLException {
        var ids = playoff(sql, season);
        var playoff = ids.playoff();
        var second = round(sql, playoff, "Places %d-%d".formatted(bestPlace, bestPlace + 3), 1, bestPlace, 2, List.of(), List.of());
        var beaten = round(sql, playoff, "Places %d-%d".formatted(bestPlace + 4, bestPlace + 7), 2, bestPlace + 4, 2, List.of(), List.of());
        var first = round(sql, playoff, "Places %d-%d".formatted(bestPlace, bestPlace + 7), 0, bestPlace, 4, second, beaten);
        if (!teams.isEmpty()) {
            for (int position : new int[] {0, 2, 3}) {
                var team = teams.get(position);
                sql.execute("update playoff_matchups set team1_id='" + team + "',winner_id='" + team + "',bye=true where id='" + first.get(position) + "'");
                sql.execute("update playoff_matchups set team" + (position % 2 + 1) + "_id='" + team + "' where id='" + second.get(position / 2) + "'");
            }
            sql.execute("update playoff_matchups set team1_id='" + teams.get(1) + "',team2_id='" + teams.get(4) + "' where id='" + first.get(1) + "'");
        }
        return new Bracket(ids.phase(), first, second, beaten);
    }

    private record Ids(UUID phase, UUID playoff) {
    }

    private static Ids playoff(Statement sql, int season) throws SQLException {
        var seasonId = UUID.randomUUID();
        var ids = new Ids(UUID.randomUUID(), UUID.randomUUID());
        sql.execute("insert into seasons(id,name,season_year,season_number) values('" + seasonId + "','Test V71 " + season + "',2026," + season + ")");
        sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + ids.phase() + "','" + seasonId + "',1,'PLACEMENT','BRACKET')");
        sql.execute("insert into playoffs(id,name,phase_id) values('" + ids.playoff() + "','Test placement','" + ids.phase() + "')");
        return ids;
    }

    private static List<UUID> round(Statement sql, UUID playoff, String label, int index, int bestPlace, int count, List<UUID> next, List<UUID> loserNext) throws SQLException {
        var round = UUID.randomUUID();
        sql.execute("insert into playoff_rounds(id,playoff_id,label,round_index,best_place) values('" + round + "','" + playoff + "','" + label + "'," + index + "," + bestPlace + ")");
        var matchups = new ArrayList<UUID>();
        for (int position = 0; position < count; position++) {
            var id = UUID.randomUUID();
            sql.execute("insert into playoff_matchups(id,round_id,bracket_position,next_matchup_id,loser_next_matchup_id) values('" + id + "','" + round + "'," + position + ","
                    + reference(next, position) + "," + reference(loserNext, position) + ")");
            matchups.add(id);
        }
        return matchups;
    }

    private static String reference(List<UUID> next, int position) {
        return next.isEmpty() ? "null" : "'" + next.get(position / 2) + "'";
    }

    private static UUID day(Statement sql, UUID phase, String label, int sort) throws SQLException {
        var id = UUID.randomUUID();
        sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + id + "','" + phase + "','" + label + "'," + sort + ")");
        return id;
    }

    private static void race(Statement sql, UUID matchup, UUID day) throws SQLException {
        sql.execute("insert into races(id,matchday_id,playoff_matchup_id) values('" + UUID.randomUUID() + "','" + day + "','" + matchup + "')");
    }

    private static List<String> column(Connection connection, String query) throws SQLException {
        var values = new ArrayList<String>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery(query)) {
            while (rows.next()) values.add(rows.getString(1));
        }
        return values;
    }
}
