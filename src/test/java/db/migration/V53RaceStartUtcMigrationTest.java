package db.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class V53RaceStartUtcMigrationTest {

    @Test
    void givenLondonWallTimes_whenMigrating_thenStoreUtcWallTimes() throws Exception {
        verifyMigration("jdbc:h2:mem:v53-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("52").load().migrate();
        var expected = new LinkedHashMap<UUID, LocalDateTime>();
        var london = new LinkedHashMap<UUID, LocalDateTime>();
        london.put(UUID.randomUUID(), LocalDateTime.parse("2026-01-10T20:00"));
        london.put(UUID.randomUUID(), LocalDateTime.parse("2026-07-01T20:30"));
        london.put(UUID.randomUUID(), LocalDateTime.parse("2026-03-29T01:30"));
        london.put(UUID.randomUUID(), LocalDateTime.parse("2026-10-25T01:30"));
        london.put(UUID.randomUUID(), null);
        var utc = new LocalDateTime[] {LocalDateTime.parse("2026-01-10T20:00"), LocalDateTime.parse("2026-07-01T19:30"),
                LocalDateTime.parse("2026-03-29T01:30"), LocalDateTime.parse("2026-10-25T00:30"), null};
        int index = 0;
        for (var id : london.keySet()) expected.put(id, utc[index++]);
        seed(url, user, password, london);

        // when
        Flyway.configure().dataSource(url, user, password).load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password);
             var query = connection.prepareStatement("SELECT date_time FROM races WHERE id = ?")) {
            for (Map.Entry<UUID, LocalDateTime> race : expected.entrySet()) {
                query.setString(1, race.getKey().toString());
                try (var rows = query.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getObject(1, LocalDateTime.class)).as("London %s", london.get(race.getKey())).isEqualTo(race.getValue());
                }
            }
        }
    }

    private static void seed(String url, String user, String password, Map<UUID, LocalDateTime> starts) throws SQLException {
        var season = UUID.randomUUID(); var phase = UUID.randomUUID(); var day = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            sql.execute("insert into seasons(id,name,season_year,season_number) values('" + season + "','Test V53',2026,1)");
            sql.execute("insert into season_phases(id,season_id,sort_index,phase_type,layout) values('" + phase + "','" + season + "',1,'REGULAR','LEAGUE')");
            sql.execute("insert into matchdays(id,phase_id,label,sort_index) values('" + day + "','" + phase + "','Test day',1)");
            try (var insert = connection.prepareStatement("insert into races(id,matchday_id,date_time) values(?,?,?)")) {
                for (var start : starts.entrySet()) {
                    insert.setString(1, start.getKey().toString());
                    insert.setString(2, day.toString());
                    insert.setObject(3, start.getValue());
                    insert.executeUpdate();
                }
            }
        }
    }
}
