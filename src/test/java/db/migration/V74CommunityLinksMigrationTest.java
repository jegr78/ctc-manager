package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.CommunityLinkValues;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

public class V74CommunityLinksMigrationTest {

    /** The links that the configuration held before the migration. */
    public static final List<CommunityLinkValues> LINKS = List.of(
            new CommunityLinkValues("CTC Discord", "https://discord.gg/Wh56Z8eg93"),
            new CommunityLinkValues("CTC YT", "https://www.youtube.com/@CommunityTeamCup"),
            new CommunityLinkValues("Shicuka YT", "https://youtube.com/@shicuka85"),
            new CommunityLinkValues("DTR YT", "https://youtube.com/@dreamteamracing4836"),
            new CommunityLinkValues("Kruentis YT", "https://www.youtube.com/@zfs_kruentis"),
            new CommunityLinkValues("GXR YT", "https://youtube.com/@gen-x-racing"),
            new CommunityLinkValues("Grey_roc YT", "https://youtube.com/@grey_rocgt"),
            new CommunityLinkValues("ZFS YT", "https://youtube.com/@zfsracing"),
            new CommunityLinkValues("TNR YT", "https://youtube.com/@theneutralsracing"),
            new CommunityLinkValues("JeGr YT", "https://youtube.com/@jegr"),
            new CommunityLinkValues("SchubertRacing YT", "https://www.youtube.com/@SchubertRacing21"));

    @Test
    void givenDatabaseWithoutLinks_whenMigrating_thenTheConfiguredLinksAreStoredInOrder() throws Exception {
        verifyMigration("jdbc:h2:mem:v74-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    @Test
    void givenConfiguredLinks_whenChecking_thenTheyAlreadyHaveTheFormTheAppStores() {
        // when / then
        assertThat(LINKS).allSatisfy(link -> assertThat(CommunityLinkValues.of(link.name(), link.url())).isEqualTo(link));
    }

    static void verifyMigration(String url, String user, String password) throws Exception {
        // given
        Flyway.configure().dataSource(url, user, password).target("73").load().migrate();

        // when
        Flyway.configure().dataSource(url, user, password).target("74").load().migrate();

        // then
        try (var connection = DriverManager.getConnection(url, user, password); var sql = connection.createStatement()) {
            var stored = new ArrayList<CommunityLinkValues>();
            var ids = new HashSet<UUID>();
            try (var rows = sql.executeQuery("select id, name, url, created_at, updated_at from community_links order by sort_index")) {
                while (rows.next()) {
                    ids.add(UUID.fromString(rows.getString(1)));
                    stored.add(new CommunityLinkValues(rows.getString(2), rows.getString(3)));
                    assertThat(rows.getTimestamp(4)).isNotNull().isEqualTo(rows.getTimestamp(5));
                }
            }
            assertThat(stored).isEqualTo(LINKS);
            assertThat(ids).as("the same IDs in every database").hasSize(11).contains(UUID.fromString("74000000-0000-4000-8000-000000000001"),
                    UUID.fromString("74000000-0000-4000-8000-00000000000b"));
            insert(connection, "\uD83C\uDFC1".repeat(40), "https://example.test/" + "x".repeat(479));
            insert(connection, "Test hyphen", "https://example.test/a-b");
            insert(connection, "Test underscore", "https://example.test/a_b");
            assertThatThrownBy(() -> insert(connection, "Test twice", "https://example.test/a-b")).as("an address twice").isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insert(connection, null, "https://example.test/nameless")).as("no name").isInstanceOf(SQLException.class);
        }
    }

    private static void insert(Connection connection, String name, String url) throws SQLException {
        try (var insert = connection.prepareStatement("insert into community_links(id,name,url,sort_index,created_at,updated_at) "
                + "values(?,?,?,11,current_timestamp,current_timestamp)")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setString(2, name);
            insert.setString(3, url);
            insert.executeUpdate();
        }
    }
}
