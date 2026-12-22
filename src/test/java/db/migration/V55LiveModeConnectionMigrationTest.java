package db.migration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V55LiveModeConnectionMigrationTest {

    @Test
    void givenClosedMigrationConnection_whenSavingLiveModes_thenValidModesAreAcceptedAndUnknownOnesRejected() throws Exception {
        // given
        String url = "jdbc:h2:mem:live-mode-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").load().migrate();

        try (var connection = DriverManager.getConnection(url, "sa", ""); var sql = connection.createStatement()) {
            for (String mode : new String[] {"TELEMETRY", "MANUAL"}) {
                // when / then
                assertThatCode(() -> sql.executeUpdate(insert(mode)))
                        .as("%s stays writable after the migration connection closed", mode).doesNotThrowAnyException();
            }
            assertThatThrownBy(() -> sql.executeUpdate(insert("FORGED")))
                    .as("an unknown live mode is rejected").isInstanceOf(SQLException.class)
                    .hasMessageContaining("Check constraint violation");
            sql.execute("SHUTDOWN");
        }
    }

    private static String insert(String mode) {
        return "INSERT INTO live_leg_states (id, race_id, mode, revision, updated_at) VALUES ('" + UUID.randomUUID() + "', '"
                + UUID.randomUUID() + "', '" + mode + "', 1, CURRENT_TIMESTAMP)";
    }
}
