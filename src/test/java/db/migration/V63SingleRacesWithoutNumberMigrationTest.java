package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V63SingleRacesWithoutNumberMigrationTest {

    @Test
    void givenNumberedPlayoffMatchdays_whenMigrating_thenOnlyTheOnlyRaceLosesItsNumber() throws Exception {
        verifyMigration("jdbc:h2:mem:v63-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("62").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var season = UUID.randomUUID();
            var phase = UUID.randomUUID();
            var playoff = UUID.randomUUID();
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V63',2026,1)");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + phase + "','" + season + "',1,'PLAYOFF','BRACKET')");
            sql.execute("insert into playoffs(id,name,phase_id) values('" + playoff + "','Test playoff','" + phase + "')");
            var single = round(sql, playoff, "Final", 1);
            var several = round(sql, playoff, "Semifinal", 2);
            race(sql, matchup(sql, single, 0, "Tie-break: winner of race 1"), day(sql, phase, "Final - Race 1", 1));
            race(sql, matchup(sql, several, 0, "Tie-break: winner of race 1"), day(sql, phase, "Semifinal 1 - Race 1", 2));
            race(sql, matchup(sql, single, 1, null), day(sql, phase, "Final 2 - Race 1", 3));
            day(sql, phase, "final 2", 4);
            race(sql, matchup(sql, single, 2, "Test own reason"), day(sql, phase, "Monza Night - Race 2", 5));
            race(sql, matchup(sql, single, 3, null), day(sql, phase, "Final 4 - Race 1", 6));
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("63").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertThat(column(connection, "SELECT label FROM matchdays ORDER BY sort_index"))
                    .as("a planned second race, a taken name and a name given by hand keep the number")
                    .containsExactly("Final", "Semifinal 1 - Race 1", "Final 2 - Race 1", "final 2", "Monza Night - Race 2", "Final 4");
            String decisions = " FROM playoff_matchups pm JOIN playoff_rounds pr ON pr.id = pm.round_id WHERE pm.bracket_position = 0 ORDER BY pr.label";
            assertThat(column(connection, "SELECT pm.decision_reason" + decisions))
                    .containsExactly("Tie-break: winner of the race", "Tie-break: winner of race 1");
            assertThat(column(connection, "SELECT pm.decision_history" + decisions))
                    .containsExactly("DECIDED TST, reason: Tie-break: winner of the race", "DECIDED TST, reason: Tie-break: winner of race 1");
            assertThat(column(connection, "SELECT decision_reason FROM playoff_matchups WHERE bracket_position = 2")).containsExactly("Test own reason");
        }
    }

    private static UUID round(Statement sql, UUID playoff, String label, int races) throws Exception {
        var id = UUID.randomUUID();
        sql.execute("insert into playoff_rounds(id,playoff_id,label,round_index,best_of_legs) values('" + id + "','" + playoff + "','" + label + "'," + races + "," + races + ")");
        return id;
    }

    private static UUID matchup(Statement sql, UUID round, int position, String reason) throws Exception {
        var id = UUID.randomUUID();
        String text = reason == null ? "null,null" : "'" + reason + "','DECIDED TST, reason: " + reason + "'";
        sql.execute("insert into playoff_matchups(id,round_id,bracket_position,decision_reason,decision_history) values('" + id + "','" + round + "'," + position + "," + text + ")");
        return id;
    }

    private static UUID day(Statement sql, UUID phase, String label, int sort) throws Exception {
        var id = UUID.randomUUID();
        sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + id + "','" + phase + "','" + label + "'," + sort + ")");
        return id;
    }

    private static void race(Statement sql, UUID matchup, UUID day) throws Exception {
        sql.execute("insert into races(id,matchday_id,playoff_matchup_id) values('" + UUID.randomUUID() + "','" + day + "','" + matchup + "')");
    }

    private static List<String> column(Connection connection, String query) throws Exception {
        var values = new ArrayList<String>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery(query)) {
            while (rows.next()) values.add(rows.getString(1));
        }
        return values;
    }
}
