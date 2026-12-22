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
class V57TimeOfDayMigrationMariaDbIT {

    @Container
    static final MariaDBContainer<?> DATABASE = new MariaDBContainer<>("mariadb:11");

    @Test
    void givenStoredTimeOfDayOnMariaDb_whenMigrating_thenKeepItAndAcceptTheFullPickLength() throws Exception {
        V57TimeOfDayMigrationTest.verifyMigration(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
    }
}
