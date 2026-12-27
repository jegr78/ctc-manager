package org.ctc.testsupport;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Component;

/** Remembers entities a test committed and removes them together with every row that refers to them. */
@Component
@RequiredArgsConstructor
public class CreatedRows {

	private final DataSource dataSource;
	private final EntityManagerFactory entityManagerFactory;
	private final Set<Reference> remembered = new LinkedHashSet<>();
	private final Map<String, List<ForeignKey>> foreignKeys = new HashMap<>();

	private record Reference(String table, Object id) {
	}

	private record ForeignKey(String table, String column, boolean hasId) {
	}

	public synchronized <T> T remember(T entity) {
		var table = Hibernate.getClass(entity).getAnnotation(Table.class).name();
		remembered.add(new Reference(table, entityManagerFactory.getPersistenceUnitUtil().getIdentifier(entity)));
		return entity;
	}

	/** Removes all remembered rows and forgets them. Rows that were rolled back or already deleted are skipped. */
	public synchronized void delete() {
		try (var connection = dataSource.getConnection()) {
			var rows = new LinkedHashSet<Reference>();
			var joinRows = new LinkedHashSet<Map.Entry<ForeignKey, Object>>();
			var open = new ArrayDeque<Reference>();
			for (var reference : remembered) {
				if (!ids(connection, reference.table(), "id", reference.id()).isEmpty()) open.add(reference);
			}
			while (!open.isEmpty()) {
				var row = open.remove();
				if (!rows.add(row)) continue;
				for (var key : foreignKeysTo(connection, row.table())) {
					if (key.hasId()) {
						ids(connection, key.table(), key.column(), row.id()).forEach(id -> open.add(new Reference(key.table(), id)));
					} else {
						joinRows.add(Map.entry(key, row.id()));
					}
				}
			}
			deleteAll(connection, rows, joinRows);
			remembered.clear();
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot remove the rows of this test", e);
		}
	}

	private static void deleteAll(Connection connection, Set<Reference> rows, Set<Map.Entry<ForeignKey, Object>> joinRows) throws SQLException {
		if (rows.isEmpty()) return;
		boolean h2 = connection.getMetaData().getDatabaseProductName().equals("H2");
		// Playoff matchups refer to each other, so no order of single deletes satisfies every foreign key.
		execute(connection, h2 ? "SET REFERENTIAL_INTEGRITY FALSE" : "SET FOREIGN_KEY_CHECKS = 0");
		try {
			for (var row : joinRows) delete(connection, row.getKey().table(), row.getKey().column(), row.getValue());
			for (var row : rows) delete(connection, row.table(), "id", row.id());
		} finally {
			execute(connection, h2 ? "SET REFERENTIAL_INTEGRITY TRUE" : "SET FOREIGN_KEY_CHECKS = 1");
		}
	}

	private List<ForeignKey> foreignKeysTo(Connection connection, String table) throws SQLException {
		var known = foreignKeys.get(table);
		if (known != null) return known;
		var keys = new ArrayList<ForeignKey>();
		var metadata = connection.getMetaData();
		boolean upperCase = metadata.storesUpperCaseIdentifiers();
		try (var result = metadata.getExportedKeys(connection.getCatalog(), connection.getSchema(), upperCase ? table.toUpperCase(Locale.ROOT) : table)) {
			while (result.next()) {
				var child = result.getString("FKTABLE_NAME");
				try (var id = metadata.getColumns(connection.getCatalog(), connection.getSchema(), child, upperCase ? "ID" : "id")) {
					keys.add(new ForeignKey(child, result.getString("FKCOLUMN_NAME"), id.next()));
				}
			}
		}
		foreignKeys.put(table, keys);
		return keys;
	}

	private static List<Object> ids(Connection connection, String table, String column, Object value) throws SQLException {
		try (var select = connection.prepareStatement("SELECT id FROM " + table + " WHERE " + column + " = ?")) {
			select.setObject(1, value);
			var ids = new ArrayList<Object>();
			try (var result = select.executeQuery()) {
				while (result.next()) ids.add(result.getObject(1));
			}
			return ids;
		}
	}

	private static void delete(Connection connection, String table, String column, Object value) throws SQLException {
		try (var delete = connection.prepareStatement("DELETE FROM " + table + " WHERE " + column + " = ?")) {
			delete.setObject(1, value);
			delete.executeUpdate();
		}
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
