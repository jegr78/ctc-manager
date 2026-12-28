package org.ctc.testsupport;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Component;

/**
 * Remembers entities that the running test class committed and removes them together with every row that refers to them
 * through a foreign key, directly or through other rows. A seeded row that refers to a created one is removed as well.
 */
@Component
@RequiredArgsConstructor
public class CreatedRows {

	private final DataSource dataSource;
	private final EntityManagerFactory entityManagerFactory;
	private final Set<Reference> remembered = new LinkedHashSet<>();
	private final Map<String, List<ForeignKey>> foreignKeys = new HashMap<>();
	private int rememberedFor;

	private static final AtomicInteger CURRENT_CLASS = new AtomicInteger();

	private record Reference(String table, Object id) {
	}

	private record ForeignKey(String table, String column, boolean hasId) {
	}

	/** Makes every instance forget what earlier test classes left behind. */
	static void startNewClass() {
		CURRENT_CLASS.incrementAndGet();
	}

	public synchronized <T> T remember(T entity) {
		forgetEarlierClasses();
		var table = Hibernate.getClass(entity).getAnnotation(Table.class).name();
		remembered.add(new Reference(table, entityManagerFactory.getPersistenceUnitUtil().getIdentifier(entity)));
		return entity;
	}

	/** Removes all remembered rows and forgets them. Rows that were rolled back or already deleted are skipped. */
	public synchronized void delete() {
		forgetEarlierClasses();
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

	private void forgetEarlierClasses() {
		if (rememberedFor != CURRENT_CLASS.get()) {
			remembered.clear();
			rememberedFor = CURRENT_CLASS.get();
		}
	}

	private static void deleteAll(Connection connection, Set<Reference> rows, Set<Map.Entry<ForeignKey, Object>> joinRows) throws SQLException {
		for (var row : joinRows) delete(connection, row.getKey().table(), row.getKey().column(), row.getValue());
		var remaining = new ArrayList<>(rows).reversed();
		while (!remaining.isEmpty()) {
			// Playoff matchups refer to each other, so a row may have to wait until the others are gone.
			var blocked = new ArrayList<Reference>();
			SQLIntegrityConstraintViolationException reason = null;
			for (var row : remaining) {
				try {
					delete(connection, row.table(), "id", row.id());
				} catch (SQLIntegrityConstraintViolationException e) {
					blocked.add(row);
					reason = e;
				}
			}
			if (blocked.size() == remaining.size()) throw reason;
			remaining = blocked;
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
}
