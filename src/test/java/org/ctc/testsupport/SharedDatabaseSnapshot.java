package org.ctc.testsupport;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** All committed rows of the shared in-memory database at one moment: table, primary key, row. */
record SharedDatabaseSnapshot(Map<String, Map<String, Row>> tables) {

    static final SharedDatabaseSnapshot EMPTY = new SharedDatabaseSnapshot(Map.of());

    static final String URL = "jdbc:h2:mem:ctcdb";

    /** Every save writes these columns, so a seeded row that was changed and restored would still differ. */
    private static final Set<String> IGNORED_COLUMNS = Set.of("UPDATED_AT");

    private static final List<String> LABEL_COLUMNS = List.of("NAME", "LABEL", "PSN_ID", "TITLE", "FILE_NAME", "POST_TYPE");

    private static final int DATABASE_NOT_FOUND = 90146;

    private static final Map<String, CachedTable> CACHE = new HashMap<>();

    private record CachedTable(long modification, Map<String, Row> rows) {
    }

    record Row(List<String> columns, List<String> values) {

        String label() {
            return LABEL_COLUMNS.stream().filter(columns::contains).map(column -> values.get(columns.indexOf(column)))
                    .filter(Objects::nonNull).findFirst().map(value -> " '" + value + "'").orElse("");
        }

        List<String> changedColumns(Row other) {
            List<String> changed = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                if (!Objects.equals(values.get(i), other.values.get(i))) {
                    changed.add(columns.get(i));
                }
            }
            return changed;
        }
    }

    /** Reads the database, or nothing if no context has created it yet. Tables without a commit since the last call come from a cache. */
    static synchronized SharedDatabaseSnapshot read() {
        try (Connection connection = DriverManager.getConnection(URL + ";IFEXISTS=TRUE", "sa", "")) {
            Map<String, Map<String, Row>> tables = new TreeMap<>();
            for (var table : lastModifications(connection).entrySet()) {
                CachedTable cached = CACHE.get(table.getKey());
                if (cached == null || cached.modification() != table.getValue()) {
                    cached = new CachedTable(table.getValue(), rows(connection, table.getKey()));
                    CACHE.put(table.getKey(), cached);
                }
                tables.put(table.getKey(), cached.rows());
            }
            return new SharedDatabaseSnapshot(tables);
        } catch (SQLException e) {
            if (e.getErrorCode() == DATABASE_NOT_FOUND) {
                return EMPTY;
            }
            throw new IllegalStateException("Cannot read the shared test database", e);
        }
    }

    boolean exists() {
        return !tables.isEmpty();
    }

    int size() {
        return tables.values().stream().mapToInt(Map::size).sum();
    }

    private static Map<String, Long> lastModifications(Connection connection) throws SQLException {
        Map<String, Long> tables = new HashMap<>();
        try (var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT TABLE_NAME, LAST_MODIFICATION FROM INFORMATION_SCHEMA.TABLES"
                        + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'")) {
            while (result.next()) {
                tables.put(result.getString(1), result.getLong(2));
            }
        }
        return tables;
    }

    private static Map<String, Row> rows(Connection connection, String table) throws SQLException {
        Set<String> primaryKey = new HashSet<>();
        try (var result = connection.getMetaData().getPrimaryKeys(null, "PUBLIC", table)) {
            while (result.next()) {
                primaryKey.add(result.getString("COLUMN_NAME"));
            }
        }
        Map<String, Row> rows = new HashMap<>();
        try (var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT * FROM \"" + table + "\"")) {
            var metadata = result.getMetaData();
            List<String> columns = new ArrayList<>();
            for (int i = 1; i <= metadata.getColumnCount(); i++) {
                columns.add(metadata.getColumnName(i));
            }
            int[] keyColumns = columns.stream().filter(column -> primaryKey.isEmpty() || primaryKey.contains(column))
                    .mapToInt(columns::indexOf).toArray();
            while (result.next()) {
                String[] values = new String[columns.size()];
                for (int i = 0; i < values.length; i++) {
                    values[i] = IGNORED_COLUMNS.contains(columns.get(i)) ? null : result.getString(i + 1);
                }
                String key = String.join("/", Arrays.stream(keyColumns).mapToObj(i -> String.valueOf(values[i])).toList());
                String unique = key;
                for (int copy = 2; rows.containsKey(unique); copy++) {
                    unique = key + " #" + copy;
                }
                rows.put(unique, new Row(columns, Arrays.asList(values)));
            }
        }
        return rows;
    }
}
