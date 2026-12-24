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

class V60OneMatchdayPerPhaseMigrationTest {

    @Test
    void givenMatchdaysPerGroup_whenMigrating_thenThoseOfOneNameBecomeOne() throws Exception {
        verifyMigration("jdbc:h2:mem:v60-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("59").load().migrate();
        var teams = new UUID[4];
        UUID regular;
        UUID swiss;
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var season = UUID.randomUUID();
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V60',2023,1)");
            for (int i = 0; i < teams.length; i++) {
                teams[i] = UUID.randomUUID();
                sql.execute("insert into teams(id,name,short_name) values('" + teams[i] + "','Test V60 " + i + "','TV60" + i + "')");
            }
            regular = phase(sql, season, 0, "REGULAR", "LEAGUE");
            swiss = phase(sql, season, 1, "PLACEMENT", "SWISS");
            var first = group(sql, regular, "Group 1");
            var second = group(sql, regular, "Group 2");
            match(sql, day(sql, regular, first, "MD 1", 1, false), teams[0], teams[1]);
            match(sql, day(sql, regular, second, "md 1 ", 6, false), teams[2], teams[3]);
            match(sql, day(sql, regular, first, "MD 2", 2, false), teams[0], teams[1]);
            match(sql, day(sql, regular, second, "MD 2", 2, true), teams[2], teams[3]);
            match(sql, day(sql, regular, first, "MD 3", 3, true), teams[0], teams[1]);
            match(sql, day(sql, regular, second, "MD 3", 3, true), teams[2], teams[3]);
            match(sql, day(sql, regular, first, "MD 4", 4, false), teams[0], teams[1]);
            match(sql, day(sql, regular, second, "MD 4", 4, false), teams[1], teams[0]);
            day(sql, regular, first, "MD 5", 5, false);
            match(sql, day(sql, regular, first, "MD 7", 7, false), teams[0], teams[1]);
            var published = day(sql, regular, second, "MD 7", 17, false);
            publish(sql, season, published, match(sql, published, teams[2], teams[3]), teams[2], teams[3]);
            sql.execute("update teams set parent_team_id='" + teams[0] + "' where id='" + teams[2] + "'");
            var driver = UUID.randomUUID();
            sql.execute("insert into drivers(id,psn_id,nickname) values('" + driver + "','Test_V60','Test V60')");
            lineup(sql, match(sql, day(sql, regular, first, "MD 8", 8, false), teams[0], teams[1]), driver, teams[0]);
            lineup(sql, match(sql, day(sql, regular, second, "MD 8", 8, false), teams[2], teams[3]), driver, teams[2]);
            day(sql, swiss, group(sql, swiss, "Swiss 1"), "Round 1", 1, false);
            day(sql, swiss, group(sql, swiss, "Swiss 2"), "Round 1", 1, false);
        }

        // when
        Flyway.configure().dataSource(url, user, password).load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password)) {
            assertThat(days(connection, regular)).as("index, label, own group, matches, races").containsExactlyInAnyOrder(
                    "1 MD 1 shared 2 2", "2 MD 2 shared 2 2",
                    "3 MD 3 shared 1 1", "3 MD 3 grouped 1 1",
                    "4 MD 4 shared 1 1", "4 MD 4 grouped 1 1",
                    "5 MD 5 shared 0 0", "7 MD 7 shared 2 2",
                    "8 MD 8 shared 1 1", "8 MD 8 grouped 1 1");
            assertThat(days(connection, swiss)).as("Swiss rounds stay with their group")
                    .containsExactly("1 Round 1 grouped 0 0", "1 Round 1 grouped 0 0");
        }
    }

    private static List<String> days(Connection connection, UUID phase) throws SQLException {
        var days = new ArrayList<String>();
        try (var select = connection.prepareStatement("""
                SELECT d.label, d.group_id, (SELECT COUNT(*) FROM matches m WHERE m.matchday_id = d.id),
                       (SELECT COUNT(*) FROM races r WHERE r.matchday_id = d.id), d.sort_index
                FROM matchdays d WHERE d.phase_id = ?""")) {
            select.setString(1, phase.toString());
            try (var rows = select.executeQuery()) {
                while (rows.next()) {
                    days.add(rows.getInt(5) + " " + rows.getString(1) + (rows.getString(2) == null ? " shared " : " grouped ") + rows.getInt(3) + " " + rows.getInt(4));
                }
            }
        }
        return days;
    }

    private static UUID phase(Statement sql, UUID season, int index, String type, String format) throws SQLException {
        var phase = UUID.randomUUID();
        sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout,format) values('" + phase + "','" + season + "',"
                + index + ",'" + type + "','GROUPS','" + format + "')");
        return phase;
    }

    private static UUID group(Statement sql, UUID phase, String name) throws SQLException {
        var group = UUID.randomUUID();
        sql.execute("insert into season_phase_groups(id,phase_id,name,sort_index) values('" + group + "','" + phase + "','" + name + "',0)");
        return group;
    }

    private static UUID day(Statement sql, UUID phase, UUID group, String label, int index, boolean deadline) throws SQLException {
        var day = UUID.randomUUID();
        sql.execute("insert into matchdays(id,phase_id,group_id,label,sort_index,pick_deadline) values('" + day + "','" + phase + "','" + group
                + "','" + label + "'," + index + "," + (deadline ? "'2023-03-01 20:00:00'" : "null") + ")");
        return day;
    }

    private static UUID match(Statement sql, UUID day, UUID home, UUID away) throws SQLException {
        var match = UUID.randomUUID();
        sql.execute("insert into matches(id,matchday_id,home_team_id,away_team_id) values('" + match + "','" + day + "','" + home + "','" + away + "')");
        var race = UUID.randomUUID();
        sql.execute("insert into races(id,matchday_id,match_id) values('" + race + "','" + day + "','" + match + "')");
        return race;
    }

    private static void lineup(Statement sql, UUID race, UUID driver, UUID team) throws SQLException {
        sql.execute("insert into race_lineups(id,race_id,driver_id,team_id) values('" + UUID.randomUUID() + "','" + race + "','" + driver
                + "','" + team + "')");
    }

    private static void publish(Statement sql, UUID season, UUID day, UUID race, UUID home, UUID away) throws SQLException {
        var hash = "a".repeat(64);
        sql.execute("insert into pick_publication_attempts(id,batch_id,race_id,season_id,original_matchday_id,original_home_team_id,"
                + "original_away_team_id,content_version,source_version,origin,output_type,content_hash,field_mask,actor_id,channel_id,"
                + "webhook_id,template_hash,request_manifest,request_hash,runtime_generation,captured_at,state,completed_at,message_id) values('"
                + UUID.randomUUID() + "','" + UUID.randomUUID() + "','" + race + "','" + season + "','" + day + "','" + home + "','" + away
                + "',1,0,'LEGACY','SETTINGS','" + hash + "',1,'test','1','1','" + hash + "','{}','" + hash
                + "','test','2023-03-01 20:00:00','SUCCEEDED','2023-03-01 20:00:01','1')");
    }
}
