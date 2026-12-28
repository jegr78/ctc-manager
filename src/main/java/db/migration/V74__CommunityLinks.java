package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Creates the community links of the website and takes over the ones that the configuration held. */
public class V74__CommunityLinks extends BaseJavaMigration {

    private record Link(String name, String url) {
    }

    private static final List<Link> LINKS = List.of(
            new Link("CTC Discord", "https://discord.gg/Wh56Z8eg93"),
            new Link("CTC YT", "https://www.youtube.com/@CommunityTeamCup"),
            new Link("Shicuka YT", "https://youtube.com/@shicuka85"),
            new Link("DTR YT", "https://youtube.com/@dreamteamracing4836"),
            new Link("Kruentis YT", "https://www.youtube.com/@zfs_kruentis"),
            new Link("GXR YT", "https://youtube.com/@gen-x-racing"),
            new Link("Grey_roc YT", "https://youtube.com/@grey_rocgt"),
            new Link("ZFS YT", "https://youtube.com/@zfsracing"),
            new Link("TNR YT", "https://youtube.com/@theneutralsracing"),
            new Link("JeGr YT", "https://youtube.com/@jegr"),
            new Link("SchubertRacing YT", "https://www.youtube.com/@SchubertRacing21"));

    @Override
    public void migrate(Context context) throws Exception {
        try (var statement = context.getConnection().createStatement()) {
            statement.execute("""
                    CREATE TABLE community_links (
                        id UUID PRIMARY KEY,
                        name VARCHAR(80) NOT NULL,
                        url VARCHAR(500) NOT NULL,
                        sort_index INT NOT NULL,
                        created_at TIMESTAMP NOT NULL,
                        updated_at TIMESTAMP NOT NULL,
                        CONSTRAINT uk_community_links_url UNIQUE (url)
                    )""");
        }
        insertLinks(context.getConnection());
    }

    /** Fills the empty table; also runs after the import of an archive that knows no links yet. */
    public static void insertLinks(Connection connection) throws SQLException {
        try (var insert = connection.prepareStatement("INSERT INTO community_links (id, name, url, sort_index, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")) {
            for (int index = 0; index < LINKS.size(); index++) {
                insert.setObject(1, new UUID(0x7400_0000_0000_4000L, 0x8000_0000_0000_0001L + index));
                insert.setString(2, LINKS.get(index).name());
                insert.setString(3, LINKS.get(index).url());
                insert.setInt(4, index);
                insert.executeUpdate();
            }
        }
    }
}
