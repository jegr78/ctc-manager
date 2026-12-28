package org.ctc.backup.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * REQUIRES_NEW audit-row writer for {@link DataImportAudit}.
 *
 * <p>{@link #recordResult(UUID, String, int, Map, Map, String, boolean)} runs in its own
 * transaction (propagation = {@link Propagation#REQUIRES_NEW}) so that an audit row written
 * during a mid-restore failure survives the outer wipe-and-restore rollback. A same-transaction
 * audit write would be rolled back together with the wipe — REQUIRES_NEW is the only correct
 * propagation.
 *
 * <p>The {@code executedBy} value is profile-aware:
 * {@code dev}/{@code local} → literal {@code "dev"};
 * otherwise → {@link SecurityContextHolder} authentication name.
 *
 * <p>JSON serialization uses {@code @Qualifier("backupObjectMapper")} so the strict backup
 * contract applies. A {@link JsonProcessingException} is re-thrown as {@link IllegalStateException}.
 *
 * <p><strong>Deliberately bypasses {@code AuditingEntityListener}</strong>:
 * {@link DataImportAudit} does NOT extend {@code BaseEntity}, so {@code executedAt} is set
 * explicitly via {@link Instant#now()} — imported timestamps must not be overwritten.
 */
@Slf4j
@Service
public class DataImportAuditService {

    /**
     * The row is written by an insert statement, because {@code save} and {@code persist} reject a new entity whose generated ID is
     * already set. The statement stores {@code executedAt} exactly as the entity reads it, which plain JDBC does not.
     */
    private final EntityManager entityManager;
    private final ObjectMapper backupObjectMapper;
    private final BackupExecutedByResolver executedByResolver;

    private static final String INSERT = "insert into DataImportAudit (id, executedAt, executedBy, schemaVersion, tableCountsWiped, "
            + "tableCountsRestored, sourceFilename, success) values (:id, :executedAt, :executedBy, :schemaVersion, :wiped, :restored, :filename, :success)";

    public DataImportAuditService(
            EntityManager entityManager,
            @Qualifier("backupObjectMapper") ObjectMapper backupObjectMapper,
            BackupExecutedByResolver executedByResolver) {
        this.entityManager = entityManager;
        this.backupObjectMapper = backupObjectMapper;
        this.executedByResolver = executedByResolver;
    }

    /**
     * Writes one audit row in its own REQUIRES_NEW transaction.
     *
     * @param auditId            pre-generated UUID for the audit row (so the caller can echo it
     *                           in the user-facing flash message before the outer tx commits)
     * @param executedByCaller   nullable / blank → service resolves via {@link Environment} +
     *                           {@link SecurityContextHolder}; non-blank caller value wins
     *                           outside the dev/local profile fork
     * @param schemaVersion      from the manifest of the imported ZIP
     * @param tableCountsWiped   map of {tableName → row count wiped}; empty map on
     *                           failure-before-wipe; serialized via {@code backupObjectMapper}
     * @param tableCountsRestored map of {tableName → row count restored}; empty map on failure
     * @param sourceFilename     original multipart filename (carried via staging UUID)
     * @param success            {@code true} only when DB commit + audit save succeeded
     * @return the saved {@link DataImportAudit} entity
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DataImportAudit recordResult(
            UUID auditId,
            String executedByCaller,
            int schemaVersion,
            Map<String, Long> tableCountsWiped,
            Map<String, Long> tableCountsRestored,
            String sourceFilename,
            boolean success) {

        Instant executedAt = Instant.now();
        String resolvedExecutedBy = executedByResolver.resolve(executedByCaller);
        String wipedJson = writeJson(tableCountsWiped);
        String restoredJson = writeJson(tableCountsRestored);

        entityManager.createQuery(INSERT)
                .setParameter("id", auditId)
                .setParameter("executedAt", executedAt)
                .setParameter("executedBy", resolvedExecutedBy)
                .setParameter("schemaVersion", schemaVersion)
                .setParameter("wiped", wipedJson)
                .setParameter("restored", restoredJson)
                .setParameter("filename", sourceFilename)
                .setParameter("success", success)
                .executeUpdate();

        long totalRestored = tableCountsRestored == null
                ? 0L
                : tableCountsRestored.values().stream().mapToLong(Long::longValue).sum();
        log.info("Audit row written: id={}, success={}, totalRestored={}",
                auditId, success, totalRestored);

        return DataImportAudit.builder()
                .id(auditId)
                .executedAt(executedAt)
                .executedBy(resolvedExecutedBy)
                .schemaVersion(schemaVersion)
                .tableCountsWiped(wipedJson)
                .tableCountsRestored(restoredJson)
                .sourceFilename(sourceFilename)
                .success(success)
                .build();
    }

    /** Serializes a (possibly null) Map to a JSON-text string using {@code backupObjectMapper}. */
    private String writeJson(Map<String, Long> map) {
        Map<String, Long> safeMap = map == null ? Map.of() : map;
        try {
            return backupObjectMapper.writeValueAsString(safeMap);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "Failed to serialize tableCounts map via backupObjectMapper", e);
        }
    }
}
