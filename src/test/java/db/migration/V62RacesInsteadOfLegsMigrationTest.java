package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V62RacesInsteadOfLegsMigrationTest {

    @Test
    void givenBracketMatchdaysNamedByLeg_whenMigrating_thenTheyAreNamedByRace() throws Exception {
        verifyMigration("jdbc:h2:mem:v62-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("61").load().migrate();
        var bracket = UUID.randomUUID();
        var regular = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var season = UUID.randomUUID();
            var playoff = UUID.randomUUID();
            var round = UUID.randomUUID();
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V62',2026,1)");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + regular + "','" + season + "',0,'REGULAR','LEAGUE')");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + bracket + "','" + season + "',1,'PLAYOFF','BRACKET')");
            sql.execute("insert into playoffs(id,name,phase_id) values('" + playoff + "','Test playoff','" + bracket + "')");
            sql.execute("insert into playoff_rounds(id,playoff_id,label,round_index) values('" + round + "','" + playoff + "','Final',0)");
            sql.execute("insert into playoff_matchups(id,round_id,bracket_position,decision_reason,decision_history) values('" + UUID.randomUUID() + "','" + round
                    + "',0,'Tie-break: race winner of leg 2','DECIDED TST (20:20), reason: Tie-break: race winner of leg 2\nREOPENED TST, reason: Test leg 2')");
            sql.execute("insert into playoff_matchups(id,round_id,bracket_position,decision_reason) values('" + UUID.randomUUID() + "','" + round
                    + "',1,'Test own reason about leg 2')");
            int sort = 101;
            for (String label : List.of("Semifinal 1 - Leg 1", "Final - Leg 2", "Final - Race 2", "Leg end party")) {
                sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + UUID.randomUUID() + "','" + bracket + "','" + label + "'," + sort++ + ")");
            }
            sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + UUID.randomUUID() + "','" + regular + "','MD 1 - Leg 1',1)");
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("62").load().migrate();

        // then
        assertThat(column(url, user, password, "SELECT label FROM matchdays WHERE phase_id = '" + bracket + "' ORDER BY sort_index"))
                .as("a name that is taken stays").containsExactly("Semifinal 1 - Race 1", "Final - Leg 2", "Final - Race 2", "Leg end party");
        assertThat(column(url, user, password, "SELECT label FROM matchdays WHERE phase_id = '" + regular + "'"))
                .as("own name outside a bracket").containsExactly("MD 1 - Leg 1");
        assertThat(column(url, user, password, "SELECT decision_reason FROM playoff_matchups ORDER BY bracket_position"))
                .containsExactly("Tie-break: winner of race 2", "Test own reason about leg 2");
        assertThat(column(url, user, password, "SELECT decision_history FROM playoff_matchups WHERE bracket_position = 0"))
                .containsExactly("DECIDED TST (20:20), reason: Tie-break: winner of race 2\nREOPENED TST, reason: Test leg 2");
    }

    private static List<String> column(String url, String user, String password, String query) throws Exception {
        var values = new ArrayList<String>();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement();
             var rows = sql.executeQuery(query)) {
            while (rows.next()) values.add(rows.getString(1));
        }
        return values;
    }
}
