package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.sql.Statement;
import java.util.TreeMap;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V56PlayoffLegLabelMigrationTest {

    @Test
    void givenSharedAutomaticLabels_whenMigrating_thenOnlyTheyGetTheBracketPosition() throws Exception {
        verifyMigration("jdbc:h2:mem:v56-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("55").load().migrate();
        var ids = new UUID[8];
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var phase = UUID.randomUUID();
            var semifinal = UUID.randomUUID();
            var finale = UUID.randomUUID();
            var season = UUID.randomUUID();
            var playoff = UUID.randomUUID();
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V56',2026,1)");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + phase + "','" + season + "',1,'PLAYOFF','BRACKET')");
            sql.execute("insert into playoffs(id,name,phase_id) values('" + playoff + "','Test playoff','" + phase + "')");
            sql.execute("insert into playoff_rounds(id,playoff_id,label,round_index) values('" + semifinal + "','" + playoff + "','Semifinal',0)");
            sql.execute("insert into playoff_rounds(id,playoff_id,label,round_index) values('" + finale + "','" + playoff + "','Final',1)");
            ids[0] = leg(sql, phase, semifinal, 0, "Semifinal - Leg 1");
            ids[1] = leg(sql, phase, semifinal, 1, "Semifinal - Leg 1");
            ids[2] = leg(sql, phase, semifinal, 1, "Semifinal - Leg 2");
            ids[3] = leg(sql, phase, finale, 0, "Final - Leg 1");
            ids[4] = leg(sql, phase, semifinal, 0, "Own name");
            ids[5] = leg(sql, phase, semifinal, 1, "Own name");
            var twice = matchup(sql, semifinal, 2);
            ids[6] = leg(sql, phase, twice, "Semifinal - Leg 3");
            ids[7] = leg(sql, phase, twice, "Semifinal - Leg 3");
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("56").load().migrate();

        // then
        var labels = new TreeMap<Integer, String>();
        try (var connection = DriverManager.getConnection(url, user, password);
             var query = connection.prepareStatement("SELECT label FROM matchdays WHERE id = ?")) {
            for (int i = 0; i < ids.length; i++) {
                query.setString(1, ids[i].toString());
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).as("matchday %d", i).isTrue();
                    labels.put(i, rows.getString(1));
                }
            }
        }
        assertThat(labels.values()).as("labels in insert order").containsExactlyInAnyOrder("Semifinal 1 - Leg 1", "Semifinal 2 - Leg 1",
                "Semifinal - Leg 2", "Final - Leg 1", "Own name", "Own name", "Semifinal 3 - Leg 3", "Semifinal 3 - Leg 4");
    }

    private static UUID leg(Statement sql, UUID phase, UUID round, int position, String label) throws Exception {
        return leg(sql, phase, matchup(sql, round, position), label);
    }

    private static UUID matchup(Statement sql, UUID round, int position) throws Exception {
        var matchup = UUID.randomUUID();
        sql.execute("insert into playoff_matchups(id,round_id,bracket_position) values('" + matchup + "','" + round + "'," + position + ")");
        return matchup;
    }

    private static UUID leg(Statement sql, UUID phase, UUID matchup, String label) throws Exception {
        var day = UUID.randomUUID();
        sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + day + "','" + phase + "','" + label + "',101)");
        sql.execute("insert into races(id,matchday_id,playoff_matchup_id) values('" + UUID.randomUUID() + "','" + day + "','" + matchup + "')");
        return day;
    }
}
