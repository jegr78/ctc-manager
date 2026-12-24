package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V61RaceDistanceUnitMigrationTest {

    @Test
    void givenStoredSeason_whenMigrating_thenItRacesByLapsAndTakesOnlyKnownUnits() throws Exception {
        verifyMigration("jdbc:h2:mem:v61-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("60").load().migrate();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + UUID.randomUUID() + "','Test V61',2023,1)");
        }

        // when
        Flyway.configure().dataSource(url, user, password).target("61").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            assertThat(unit(sql)).as("a stored season").isEqualTo("LAPS");
            sql.execute("update seasons set race_distance_unit = 'MINUTES'");
            assertThat(unit(sql)).isEqualTo("MINUTES");
            assertThatThrownBy(() -> sql.execute("update seasons set race_distance_unit = 'HOURS'")).isInstanceOf(SQLException.class);
        }
    }

    private static String unit(java.sql.Statement sql) throws SQLException {
        try (var rows = sql.executeQuery("select race_distance_unit from seasons")) {
            rows.next();
            return rows.getString(1);
        }
    }
}
