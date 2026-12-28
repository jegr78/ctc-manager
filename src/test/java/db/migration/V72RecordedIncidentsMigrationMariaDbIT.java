package db.migration;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@EnabledIfSystemProperty(named = "docker.available", matches = "true")
@Tag("integration")
class V72RecordedIncidentsMigrationMariaDbIT {

    @Container
    static final MariaDBContainer<?> DATABASE = new MariaDBContainer<>("mariadb:11");

    @Test
    void givenStoredRaceOnMariaDb_whenMigrating_thenIncidentsWithFullTextsKeepTheirRaceAndNumber() throws Exception {
        V72RecordedIncidentsMigrationTest.verifyMigration(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
    }
}
