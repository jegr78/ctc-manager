package db.migration;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Converts races.date_time from London wall-clock time to UTC wall-clock time. */
public class V53__RaceStartsInUtc extends BaseJavaMigration {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        try (var select = connection.prepareStatement("SELECT id, date_time FROM races WHERE date_time IS NOT NULL");
             var update = connection.prepareStatement("UPDATE races SET date_time = ? WHERE id = ?");
             var rows = select.executeQuery()) {
            while (rows.next()) {
                var london = rows.getObject(2, LocalDateTime.class);
                update.setObject(1, LocalDateTime.ofInstant(london.atZone(LONDON).toInstant(), ZoneOffset.UTC));
                update.setObject(2, rows.getObject(1));
                update.addBatch();
            }
            update.executeBatch();
        }
    }
}
