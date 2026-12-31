package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V77RosterRequestsMigrationTest {

    @Test
    void givenStoredSeason_whenMigrating_thenRequestsKeepTeamAndDriverAndLeaveWithTheSeason() throws Exception {
        verifyMigration("jdbc:h2:mem:v77-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        var season = UUID.randomUUID();
        var team = UUID.randomUUID();
        var driver = UUID.randomUUID();
        var batch = UUID.randomUUID();
        Flyway.configure().dataSource(url, user, password).target("76").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V77',2023,1)");
            sql.execute("insert into teams(id,name,short_name) values('" + team + "','Test V77 Team','T-V77')");
            sql.execute("insert into drivers(id,psn_id,nickname) values('" + driver + "','Test_V77','Test V77')");
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("77").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            assertThat(count(sql, "discord_global_config where team_manager_role_id is not null")).as("no Team Manager role is set").isZero();

            int position = 0;
            for (var kind : List.of("ADD", "REMOVE", "RENAME", "BRING_BACK")) insert(connection, season, team, driver, batch, position++, kind, "OPEN");
            for (var status : List.of("APPROVED", "REJECTED", "WITHDRAWN", "CLOSED")) insert(connection, season, team, null, batch, position++, "ADD", status);
            assertThatThrownBy(() -> insert(connection, season, team, driver, batch, 100, "MOVE", "OPEN")).as("unknown kind").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insert(connection, season, team, driver, batch, 101, "ADD", "PENDING")).as("unknown status").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insert(connection, season, team, driver, batch, 0, "ADD", "OPEN")).as("a position twice").isInstanceOf(SQLException.class);
            insert(connection, season, team, driver, UUID.randomUUID(), 0, "ADD", "OPEN");

            assertThatThrownBy(() -> sql.execute("delete from drivers where id = '" + driver + "'")).as("the driver stays").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.execute("delete from teams where id = '" + team + "'")).as("the team stays").isInstanceOf(SQLException.class);
            assertThat(count(sql, "roster_requests")).isEqualTo(9);

            sql.execute("delete from seasons where id = '" + season + "'");
            assertThat(count(sql, "roster_requests")).as("requests leave with their season").isZero();
        }
    }

    private static void insert(Connection connection, UUID season, UUID team, UUID driver, UUID batch, int position, String kind, String status)
            throws SQLException {
        try (var insert = connection.prepareStatement("insert into roster_requests(id,season_id,team_id,driver_id,batch_id,position,kind,status,psn_id,display_name,"
                + "channel_id,submitted_by,submitted_at,decided_by,decided_at,reason,created_at,updated_at) "
                + "values(?,?,?,?,?,?,?,?,?,?,?,?,current_timestamp,?,current_timestamp,?,current_timestamp,current_timestamp)")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setObject(2, season);
            insert.setObject(3, team);
            insert.setObject(4, driver);
            insert.setObject(5, batch);
            insert.setInt(6, position);
            insert.setString(7, kind);
            insert.setString(8, status);
            insert.setString(9, "P".repeat(16));
            insert.setString(10, "\u20AC".repeat(64));
            insert.setString(11, "1".repeat(20));
            insert.setString(12, "1".repeat(20));
            insert.setString(13, "A".repeat(128));
            insert.setString(14, "\u20AC".repeat(300));
            insert.executeUpdate();
        }
    }

    private static int count(Statement sql, String source) throws SQLException {
        try (var rows = sql.executeQuery("select count(*) from " + source)) {
            rows.next();
            return rows.getInt(1);
        }
    }
}
