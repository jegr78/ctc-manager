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

class V69TeamSignupsMigrationTest {

    @Test
    void givenStoredSeason_whenMigrating_thenSignupsAreClosedAndTheirTablesFollowSeasonAndTeam() throws Exception {
        verifyMigration("jdbc:h2:mem:v69-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        var season = UUID.randomUUID();
        var team = UUID.randomUUID();
        var seasonTeam = UUID.randomUUID();
        var signup = UUID.randomUUID();
        Flyway.configure().dataSource(url, user, password).target("68").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V69',2023,1)");
            sql.execute("insert into teams(id,name,short_name) values('" + team + "','Test V69 Team','T-V69')");
            sql.execute("insert into season_teams(id,season_id,team_id) values('" + seasonTeam + "','" + season + "','" + team + "')");
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("69").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            assertThat(count(sql, "seasons where signup_open = false and signup_closes_at is null")).as("a stored season is closed").isEqualTo(1);
            sql.execute("update seasons set signup_closes_at = '2035-03-28 02:30:00'");
            assertThat(count(sql, "seasons where signup_closes_at = '2035-03-28 02:30:00'"))
                    .as("a closing time can be stored").isEqualTo(1);
            assertThat(count(sql, "discord_global_config where signup_channel_id is not null")).as("no signups channel is set").isZero();

            insertSignup(connection, signup, season, seasonTeam, "APPROVED");
            for (var status : List.of("OPEN", "REJECTED")) insertSignup(connection, UUID.randomUUID(), season, null, status);
            assertThatThrownBy(() -> insertSignup(connection, UUID.randomUUID(), season, null, "PENDING")).isInstanceOf(SQLException.class);
            for (var role : List.of("MANAGER", "STEWARD", "BROADCASTER")) {
                insertPerson(connection, "team_signup_people", "signup_id", signup, role);
                insertPerson(connection, "season_team_people", "season_team_id", seasonTeam, role);
            }
            assertThatThrownBy(() -> insertPerson(connection, "team_signup_people", "signup_id", signup, "DRIVER")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertPerson(connection, "season_team_people", "season_team_id", seasonTeam, "DRIVER")).isInstanceOf(SQLException.class);

            sql.execute("delete from season_teams where id = '" + seasonTeam + "'");
            assertThat(count(sql, "season_team_people")).as("people leave with their season team").isZero();
            assertThat(count(sql, "team_signups where status = 'APPROVED' and season_team_id is null"))
                    .as("the approved signup outlives its season team").isEqualTo(1);

            sql.execute("delete from seasons where id = '" + season + "'");
            assertThat(count(sql, "team_signups")).as("signups leave with their season").isZero();
            assertThat(count(sql, "team_signup_people")).as("people leave with their signup").isZero();
        }
    }

    private static void insertSignup(Connection connection, UUID id, UUID season, UUID seasonTeam, String status) throws SQLException {
        try (var insert = connection.prepareStatement("insert into team_signups(id,season_id,status,name,short_name,submitted_at,season_team_id,created_at,updated_at) "
                + "values(?,?,?,?,?,current_timestamp,?,current_timestamp,current_timestamp)")) {
            insert.setObject(1, id);
            insert.setObject(2, season);
            insert.setString(3, status);
            insert.setString(4, "N".repeat(100));
            insert.setString(5, "S".repeat(10));
            insert.setObject(6, seasonTeam);
            insert.executeUpdate();
        }
    }

    private static void insertPerson(Connection connection, String table, String owner, UUID ownerId, String role) throws SQLException {
        try (var insert = connection.prepareStatement("insert into " + table + "(id," + owner + ",role,name,created_at,updated_at) "
                + "values(?,?,?,?,current_timestamp,current_timestamp)")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setObject(2, ownerId);
            insert.setString(3, role);
            insert.setString(4, "P".repeat(64));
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
