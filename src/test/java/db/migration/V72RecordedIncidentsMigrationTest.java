package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V72RecordedIncidentsMigrationTest {

    private static final String TEXT = "\uD83C\uDFC1".repeat(2000);

    @Test
    void givenStoredRace_whenMigrating_thenIncidentsWithFullTextsKeepTheirRaceAndNumber() throws Exception {
        verifyMigration("jdbc:h2:mem:v72-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        var season = UUID.randomUUID();
        var phase = UUID.randomUUID();
        var matchday = UUID.randomUUID();
        var race = UUID.randomUUID();
        var team = UUID.randomUUID();
        Flyway.configure().dataSource(url, user, password).target("69").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V72',2023,1)");
            sql.execute("insert into season_phases(id,season_id,phase_type,layout,sort_index,created_at,updated_at) values('"
                    + phase + "','" + season + "','REGULAR','LEAGUE',0,current_timestamp,current_timestamp)");
            sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + matchday + "','" + phase + "','Test V72',1)");
            sql.execute("insert into races(id,matchday_id) values('" + race + "','" + matchday + "')");
            sql.execute("insert into teams(id,name,short_name) values('" + team + "','Test V72 Team','T-V72')");
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("72").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            insert(connection, race, team, 1, "R".repeat(500));
            insert(connection, race, null, 2, null);
            insert(connection, race, null, 3, null);
            assertThatThrownBy(() -> insert(connection, race, null, 1, null)).as("a number twice").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insert(connection, race, null, 4, "R".repeat(500))).as("a reference twice").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.execute("delete from races where id = '" + race + "'")).as("the race keeps its incidents").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.execute("delete from teams where id = '" + team + "'")).as("the reporting team stays").isInstanceOf(SQLException.class);
            try (var rows = sql.executeQuery("select decision, involved_drivers from recorded_incidents where case_number = 1")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(TEXT);
                assertThat(rows.getString(2)).isEqualTo("\u20AC".repeat(2000));
            }
        }
    }

    private static void insert(Connection connection, UUID race, UUID team, int number, String reference) throws SQLException {
        String text = TEXT;
        try (var insert = connection.prepareStatement("insert into recorded_incidents(id,race_id,case_number,reporting_team_id,location,involved_drivers,"
                + "description,analysis,decision,decision_date,evidence_links,source_url,external_reference,created_at,updated_at) "
                + "values(?,?,?,?,?,?,?,?,?,current_date,?,?,?,current_timestamp,current_timestamp)")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setObject(2, race);
            insert.setInt(3, number);
            insert.setObject(4, team);
            insert.setString(5, "\u20AC".repeat(200));
            insert.setString(6, "\u20AC".repeat(2000));
            insert.setString(7, text);
            insert.setString(8, text);
            insert.setString(9, text);
            insert.setString(10, text);
            insert.setString(11, "S".repeat(500));
            insert.setString(12, reference);
            insert.executeUpdate();
        }
    }
}
