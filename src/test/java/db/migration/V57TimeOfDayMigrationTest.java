package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V57TimeOfDayMigrationTest {

    @Test
    void givenStoredTimeOfDay_whenMigrating_thenKeepItAndAcceptTheFullPickLength() throws Exception {
        verifyMigration("jdbc:h2:mem:v57-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("56").load().migrate();
        var stored = UUID.randomUUID();
        var empty = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var phase = UUID.randomUUID();
            var season = UUID.randomUUID();
            var day = UUID.randomUUID();
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V57',2026,1)");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + phase + "','" + season + "',0,'REGULAR','LEAGUE')");
            sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + day + "','" + phase + "','Test day',1)");
            for (var settings : new UUID[] {stored, empty}) {
                var race = UUID.randomUUID();
                sql.execute("insert into races(id,matchday_id) values('" + race + "','" + day + "')");
                sql.execute("insert into race_settings(id,race_id,time_of_day) values('" + settings + "','" + race + "'," + (settings == stored ? "'Sunset'" : "null") + ")");
            }
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("57").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password);
             var query = connection.prepareStatement("select time_of_day from race_settings where id = ?");
             var update = connection.prepareStatement("update race_settings set time_of_day = ? where id = ?")) {
            assertThat(time(query, stored)).as("a stored time survives").isEqualTo("Sunset");
            assertThat(time(query, empty)).as("the column stays optional").isNull();
            update.setString(1, "x".repeat(255));
            update.setString(2, empty.toString());
            update.executeUpdate();
            assertThat(time(query, empty)).as("the column takes 255 characters").hasSize(255);
        }
    }

    private static String time(java.sql.PreparedStatement query, UUID settings) throws Exception {
        query.setString(1, settings.toString());
        try (var rows = query.executeQuery()) {
            assertThat(rows.next()).as("settings row %s", settings).isTrue();
            return rows.getString(1);
        }
    }
}
