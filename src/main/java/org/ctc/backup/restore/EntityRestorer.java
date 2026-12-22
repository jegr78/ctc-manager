package org.ctc.backup.restore;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPI — restores a single entity's JSON-array slice into its target table.
 *
 * <p>Implementations live under {@code org.ctc.backup.restore.entity.<Entity>Restorer} and are
 * discovered as Spring {@code @Component} beans. The orchestrator
 * ({@code BackupImportService.execute(...)}) iterates
 * {@link org.ctc.backup.schema.BackupSchema#getExportOrder()}, looks each
 * {@link org.ctc.backup.schema.EntityRef#tableName()} up in a {@code Map<String, EntityRestorer>}
 * keyed by {@link #tableName()}, and invokes {@link #restore(List, JdbcTemplate)} per entity
 * batch.
 *
 * <p>The interface is intentionally collapsed to one {@code restore(rows, jdbcTemplate)}
 * method per batch, plus {@link #restoreSelfReferences} for a self-FK such as
 * {@code parent_team_id}, whose target may only arrive with a later batch. Per-{@code Restorer} unit tests assert on the emitted SQL via a spy
 * {@link JdbcTemplate}.
 *
 * <p>The {@code JdbcTemplate} parameter (not a field) lets the orchestrator pass the
 * transaction-bound template into every batch and keeps each {@code Restorer} stateless and
 * trivially mock-testable.
 *
 * <p>Implementations MUST NOT call any JPA repository {@code save}/{@code saveAll}/{@code merge}
 * on the restore path: the entire point of the {@code JdbcTemplate.batchUpdate} detour is to
 * bypass {@link org.ctc.domain.model.BaseEntity}'s {@code AuditingEntityListener} so that
 * imported {@code created_at} / {@code updated_at} values survive verbatim.
 *
 * <p>Implementations are plain Java classes — this is a plain interface (a 24-permits sealed
 * type would be over-engineering for a feature touched once per milestone).
 */
public interface EntityRestorer {

    /**
     * Returns the snake_case table name of the entity this restorer owns.
     *
     * <p>The returned value MUST equal the corresponding
     * {@link org.ctc.backup.schema.EntityRef#tableName()} entry produced by
     * {@link org.ctc.backup.schema.BackupSchema#getExportOrder()} so the orchestrator
     * lookup keyed by table name resolves without ambiguity.
     *
     * @return snake_case table name, never {@code null}
     */
    String tableName();

    /**
     * Restores the given rows into this entity's target table using bulk JDBC.
     *
     * <p>Default discipline (24 of 24 implementations): build the {@code INSERT INTO ... VALUES
     * (?, ?, ...)} template as a {@code private static final} constant inside the implementation
     * and call {@link JdbcTemplate#batchUpdate(String, java.util.List, int,
     * org.springframework.jdbc.core.ParameterizedPreparedStatementSetter)} (batch size = 500).
     * A table with a self-FK inserts {@code NULL} here and names the field in
     * {@link #selfReferenceField()}.
     *
     * @param rows         the JSON rows to restore, in source-file order (never {@code null};
     *                     may be empty)
     * @param jdbcTemplate the transaction-bound template the orchestrator owns; never
     *                     {@code null}
     */
    void restore(List<JsonNode> rows, JdbcTemplate jdbcTemplate);

    /** The JSON field that names another row of the same table, or {@code null}. {@link #restore} leaves its column empty. */
    default String selfReferenceField() {
        return null;
    }

    /** Sets the self reference of the given rows; called once after the last batch of the table, when every target exists. */
    default void restoreSelfReferences(List<JsonNode> rows, JdbcTemplate jdbcTemplate) {
    }
}
