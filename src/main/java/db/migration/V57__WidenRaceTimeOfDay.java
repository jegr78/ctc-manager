package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Gives the race settings the 255 characters that a pick may use for its time of day. */
public class V57__WidenRaceTimeOfDay extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        try (var statement = connection.createStatement()) {
            if ("H2".equals(connection.getMetaData().getDatabaseProductName())) {
                statement.execute("ALTER TABLE race_settings ALTER COLUMN time_of_day VARCHAR(255)");
            } else {
                statement.execute("ALTER TABLE race_settings MODIFY COLUMN time_of_day VARCHAR(255) NULL");
            }
        }
    }
}
