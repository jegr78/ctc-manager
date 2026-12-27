package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V68PlayoffHomeRacesMigrationTest {

    @Test
    void givenPlayoffRacesWithTeamOneAtHome_whenMigrating_thenOnlyTheEvenRacesTurn() throws Exception {
        verifyMigration("jdbc:h2:mem:v68-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("67").load().migrate();
        Fixture data;
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            data = new Fixture(sql);
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("68").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertAligned(connection, data);
            connection.setAutoCommit(true);
            V68__PlayoffHomeRaces.align(connection);
            assertAligned(connection, data);
        }
    }

    private static void assertAligned(Connection connection, Fixture data) throws SQLException {
        for (int i = 0; i < 3; i++) assertTeams(connection, data.three[i], i == 1 ? data.reversed() : null, "race " + (i + 1) + " of three");
        assertTeams(connection, data.two[0], null, "race 1 of two");
        assertTeams(connection, data.two[1], data.reversed(), "race 2 of two");
        assertTeams(connection, data.one, null, "the only race");
        assertTeams(connection, data.startsLater, null, "race 1 that starts second");
        assertTeams(connection, data.startsEarlier, data.reversed(), "race 2 that starts first");
        assertTeams(connection, data.undatedFirst, null, "race 1 without a start");
        assertTeams(connection, data.datedSecond, data.reversed(), "race 2 that alone has a start");
        assertTeams(connection, data.openMatchup, null, "race 2 while a team is unknown");
        assertTeams(connection, data.ownTeams[0], data.reversed(), "teams that were set already");
        assertTeams(connection, data.ownTeams[1], null, "race 2 beside a race with its own teams");
        assertTeams(connection, data.penalized[0], null, "race 1 beside a race with penalty history");
        assertTeams(connection, data.penalized[1], null, "race 2 with penalty history");
        assertTeams(connection, data.picked[0], null, "race 1 beside a race with a pick");
        assertTeams(connection, data.picked[1], null, "race 2 with a pick");
        assertTeams(connection, data.imported, null, "race 2 of an imported match");
        assertTeams(connection, data.usedEntry[0], null, "race 1 beside a race with a pool entry its new home team used");
        assertTeams(connection, data.usedEntry[1], null, "race 2 with a pool entry its new home team used");
        assertTeams(connection, data.named[0], null, "the race named Race 1");
        assertTeams(connection, data.named[1], null, "the race named Race 3");
        assertTeams(connection, data.onlyRaceTwo, data.reversed(), "the race named Race 2 without a race 1");
        assertTeams(connection, data.freeEntry, data.reversed(), "race 2 with a free pool entry");
    }

    private static void assertTeams(Connection connection, UUID race, String expected, String what) throws SQLException {
        try (var select = connection.prepareStatement("SELECT home_team_id, away_team_id FROM races WHERE id = ?")) {
            select.setString(1, race.toString());
            try (var rows = select.executeQuery()) {
                assertThat(rows.next()).as(what).isTrue();
                String home = rows.getString(1);
                String away = rows.getString(2);
                assertThat(home == null && away == null ? null : home + "/" + away).as(what).isEqualTo(expected);
            }
        }
    }

    private static final class Fixture {
        private final Statement sql;
        private final UUID season = UUID.randomUUID();
        private final UUID phase = UUID.randomUUID();
        private final UUID round = UUID.randomUUID();
        private final UUID alpha;
        private final UUID bravo;
        private int position;
        private int order;
        final UUID[] three;
        final UUID[] two;
        final UUID one;
        final UUID startsLater;
        final UUID startsEarlier;
        final UUID undatedFirst;
        final UUID datedSecond;
        final UUID openMatchup;
        final UUID[] ownTeams;
        final UUID[] penalized;
        final UUID[] picked;
        final UUID imported;
        final UUID[] usedEntry;
        final UUID freeEntry;
        final UUID[] named;
        final UUID onlyRaceTwo;

        Fixture(Statement sql) throws SQLException {
            this.sql = sql;
            var playoff = UUID.randomUUID();
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V68',2026,1)");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + phase + "','" + season + "',1,'PLAYOFF','BRACKET')");
            sql.execute("insert into playoffs(id,name,phase_id) values('" + playoff + "','Test playoff','" + phase + "')");
            sql.execute("insert into playoff_rounds(id,playoff_id,label,round_index,best_of_legs) values('" + round + "','" + playoff + "','Final',0,2)");
            alpha = team("TV68A");
            bravo = team("TV68B");
            var charlie = team("TV68C");

            three = races(matchup(alpha, bravo), null, null, null);
            two = races(matchup(alpha, bravo), "2026-05-01 18:00:00", "2026-05-01 19:00:00");
            one = races(matchup(alpha, bravo), "2026-05-01 18:00:00")[0];
            var swapped = races(matchup(alpha, bravo), "2026-05-08 18:00:00", "2026-05-01 18:00:00");
            startsLater = swapped[0];
            startsEarlier = swapped[1];
            var partly = races(matchup(alpha, bravo), null, "2026-05-01 18:00:00");
            undatedFirst = partly[0];
            datedSecond = partly[1];
            openMatchup = races(matchup(alpha, null), null, null)[1];
            ownTeams = races(matchup(alpha, bravo), null, null);
            sql.execute("update races set home_team_id='" + bravo + "', away_team_id='" + alpha + "' where id='" + ownTeams[0] + "'");

            penalized = races(matchup(alpha, bravo), null, null);
            sql.execute("insert into race_penalty_revisions(id,race_id,season_id,phase_id,matchday_id,home_team_id,away_team_id,revision_number,home_penalty,"
                    + "away_penalty,home_gross,away_gross,reason,actor_id,result_fingerprint,created_at,updated_at) select '" + UUID.randomUUID() + "',id,'" + season
                    + "','" + phase + "',matchday_id,'" + alpha + "','" + bravo + "',1,5,0,20,20,'Test penalty','Test manager','" + "0".repeat(64)
                    + "','2026-05-01 20:00:00','2026-05-01 20:00:00' from races where id='" + penalized[1] + "'");
            picked = races(matchup(charlie, bravo), null, null);
            sql.execute("insert into matchday_picks(id,race_id,season_id,team_id,original_matchday_id,original_away_team_id) select '" + UUID.randomUUID()
                    + "',id,'" + season + "','" + charlie + "',matchday_id,'" + bravo + "' from races where id='" + picked[1] + "'");

            var importedLegs = races(matchup(alpha, bravo), null, null);
            imported = importedLegs[1];
            var match = UUID.randomUUID();
            sql.execute("insert into matches(id,matchday_id,home_team_id,away_team_id) select '" + match + "',matchday_id,'" + alpha + "','" + bravo
                    + "' from races where id='" + imported + "'");
            sql.execute("update races set match_id='" + match + "' where id in ('" + importedLegs[0] + "','" + imported + "')");

            var used = entry(0);
            usedEntry = races(matchup(alpha, bravo), null, null);
            choose(usedEntry[1], used);
            choose(races(matchup(bravo, alpha), (String) null)[0], used);
            freeEntry = races(matchup(alpha, bravo), null, null)[1];
            choose(freeEntry, entry(1));
            named = races(matchup(alpha, bravo), null, null);
            name(named[0], "Final 90 - Race 1");
            name(named[1], "Final 90 - Race 3");
            onlyRaceTwo = races(matchup(alpha, bravo), (String) null)[0];
            name(onlyRaceTwo, "Final 91 - Race 2");
        }

        private void name(UUID race, String label) throws SQLException {
            sql.execute("update matchdays set label='" + label + "' where id=(select matchday_id from races where id='" + race + "')");
        }

        String reversed() {
            return bravo + "/" + alpha;
        }

        private UUID team(String shortName) throws SQLException {
            var id = UUID.randomUUID();
            sql.execute("insert into teams(id,name,short_name) values('" + id + "','Test " + shortName + "','" + shortName + "')");
            return id;
        }

        private UUID matchup(UUID first, UUID second) throws SQLException {
            var id = UUID.randomUUID();
            sql.execute("insert into playoff_matchups(id,round_id,bracket_position,team1_id,team2_id) values('" + id + "','" + round + "'," + position++
                    + ",'" + first + "'," + (second == null ? "null" : "'" + second + "'") + ")");
            return id;
        }

        private UUID[] races(UUID matchup, String... starts) throws SQLException {
            var races = new UUID[starts.length];
            for (int i = 0; i < starts.length; i++) {
                var day = UUID.randomUUID();
                races[i] = UUID.randomUUID();
                sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + day + "','" + phase + "','Test day " + order + "'," + order++ + ")");
                sql.execute("insert into races(id,matchday_id,playoff_matchup_id,date_time) values('" + races[i] + "','" + day + "','" + matchup + "',"
                        + (starts[i] == null ? "null" : "'" + starts[i] + "'") + ")");
            }
            return races;
        }

        private UUID entry(int index) throws SQLException {
            var id = UUID.randomUUID();
            sql.execute("insert into season_car_pool_entries(id,season_id,label,sort_index) values('" + id + "','" + season + "','Test entry " + index + "'," + index + ")");
            return id;
        }

        private void choose(UUID race, UUID entry) throws SQLException {
            sql.execute("update races set car_pool_entry_id='" + entry + "' where id='" + race + "'");
        }
    }
}
