package org.ctc.backup.service;

import db.migration.V56__DistinctPlayoffLegLabels;
import db.migration.V60__OneMatchdayPerPhase;
import db.migration.V62__RacesInsteadOfLegs;
import db.migration.V63__SingleRacesWithoutNumber;
import db.migration.V68__PlayoffHomeRaces;
import db.migration.V71__PlacementRoundNames;
import db.migration.V74__CommunityLinks;
import static org.ctc.util.LogSanitizer.sanitize;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import lombok.extern.slf4j.Slf4j;
import org.ctc.backup.audit.BackupExecutedByResolver;
import org.ctc.backup.audit.DataImportAuditService;
import org.ctc.backup.dto.BackupImportPreview;
import org.ctc.backup.dto.BackupImportResult;
import org.ctc.backup.dto.EntityRowCount;
import org.ctc.backup.event.BackupImportSucceededEvent;
import org.ctc.backup.exception.AutoBackupBeforeImportException;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.backup.exception.BackupArchiveException.Reason;
import org.ctc.backup.exception.BackupImportException;
import org.ctc.backup.exception.UploadsPreflightFailedException;
import org.ctc.backup.exception.UploadsSwapPreflightException;
import org.ctc.backup.io.LimitedInputStream;
import org.ctc.backup.restore.EntityRestorer;
import org.ctc.backup.restore.RestoreFailureInjector;
import org.ctc.backup.schema.BackupManifest;
import org.ctc.backup.schema.BackupSchema;
import org.ctc.backup.schema.EntityRef;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.GenericTypeResolver;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.ctc.backup.schema.CatalogImageBackupValidator;
import java.util.LinkedHashSet;
import java.util.HashSet;

/**
 * Stateless orchestrator for the backup import pipeline.
 *
 * <p>Preview surface: {@link #stage(MultipartFile)}, {@link #reparse(UUID)},
 * {@link #deleteStagingFile(UUID)}.
 *
 * <p>Execute surface: {@link #execute(UUID)} — single {@code @Transactional} method
 * backed by package-private helpers {@link #wipeAllTables(Map)} and
 * {@link #restoreAll(Path, Map)}.
 *
 * <p>The execute method:
 * <ol>
 *   <li>Locates the staged ZIP + sidecar.</li>
 *   <li>Reads the manifest (re-validates schemaVersion).</li>
 *   <li>Wipes every table in {@link BackupSchema#getExportOrder()} reverse order via
 *       native {@code DELETE FROM <table>} after three self-FK pre-step UPDATEs
 *       ({@code teams.parent_team_id}, {@code season_teams.successor_season_team_id},
 *       {@code playoff_matchups.next_matchup_id}). {@code em.flush() + em.clear()} drops the
 *       L1 cache.</li>
 *   <li>Restores each entity via {@code JdbcTemplate.batchUpdate} through the
 *       {@link EntityRestorer @Component} beans — bypasses {@code AuditingEntityListener} so
 *       imported {@code created_at} / {@code updated_at} survive verbatim.</li>
 *   <li>Extracts the staged {@code uploads/} tree to
 *       {@code data/.import-backups/<ts>/uploads-new/}.</li>
 *   <li>Publishes {@link BackupImportSucceededEvent} as the LAST statement inside the try
 *       block — Spring's TX-aware buffering defers the AFTER_COMMIT listener.</li>
 *   <li>On any exception: SLF4J ERROR + REQUIRES_NEW {@code success=false} audit row
 *       (survives the outer rollback) + best-effort cleanup of {@code uploads-new/}
 *       + throw {@link BackupImportException} carrying the audit-row UUID for the
 *       controller flash.</li>
 * </ol>
 *
 * <p><strong>Staging-file lifecycle:</strong>
 * <ul>
 *   <li>{@link #stage}: on any {@link BackupArchiveException} or {@link IOException},
 *       the staged file is deleted in a {@code finally} block. On success, the file
 *       survives for the execute step.</li>
 *   <li>{@link #reparse}: never deletes the staging file — execute inherits it.
 *       The startup-sweep is the safety net for stale files.</li>
 *   <li>{@link #deleteStagingFile}: idempotent, swallows all {@code IOException}
 *       (never throws). Called from the cancel-button controller.</li>
 *   <li>{@link #execute}: success path delegates staging-file cleanup to the
 *       AFTER_COMMIT listener via the published event. Failure path leaves the staging
 *       file in place so the operator can retry without re-uploading.</li>
 * </ul>
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class BackupImportService {

    /** ZIP magic bytes: PK\x03\x04 (local file header signature). */
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};

    /**
     * Schema-version acceptance set. The importer accepts any version in this set;
     * v1 backups carry only the pre-v1.13 entity surface ({@code DiscordGlobalConfig} /
     * {@code DiscordPost} entries are absent and stay empty after import — the
     * {@code DiscordGlobalConfigService.getOrInitialize()} fallback self-heals on first
     * page-load). v1 and v2 backups carry no {@code site_slugs}; the site generation stores
     * fresh slugs after import. Versions 1 through 3 may omit pool tables. Versions outside
     * the supported set are refused with {@link Reason#SCHEMA_MISMATCH}.
     *
     * <p>Declared as a {@link LinkedHashSet} so the iteration order is stable
     * (ascending integer order) — used directly inside the error message via
     * {@code SUPPORTED_SCHEMA_VERSIONS.toString()}, where {@code Set.of(1, 2)} produces
     * a hash-randomised order that breaks message-matching assertions.
     */
    static final Set<Integer> SUPPORTED_SCHEMA_VERSIONS = new LinkedHashSet<>(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45));

    /** Tables an older schema version never exported; they may be absent when the manifest announces no rows. */
    static final Set<String> INCIDENT_TABLES = Set.of("incident_match_contexts", "incident_report_windows", "incident_reports", "incident_report_revisions", "incident_report_events", "incident_deliveries", "incident_thread_publications", "incident_rulings", "incident_ruling_revisions", "incident_ruling_publications");
    static final Set<String> LINEUP_TABLES = Set.of("lineup_submissions", "lineup_submission_revisions", "lineup_window_events");
    static final Set<String> IMAGE_TABLES = Set.of("car_images", "track_images");
    static final Set<String> MUSIC_TABLES = Set.of("music_tracks");
    static final Set<String> INFO_GRAPHIC_TABLES = Set.of("info_graphics");
    static final Set<String> POWER_RANKING_TABLES = Set.of("power_rankings");
    static final Set<String> TEAM_SIGNUP_TABLES = Set.of("team_signups", "team_signup_people", "season_team_people");
    static final Set<String> RECORDED_INCIDENT_TABLES = Set.of("recorded_incidents");
    static final Set<String> COMMUNITY_LINK_TABLES = Set.of("community_links");
    static final Set<String> ROSTER_REQUEST_TABLES = Set.of("roster_requests");
    static final Map<Integer, Set<String>> TABLES_ABSENT_IN_SCHEMA = beforeRosterRequests(beforeCommunityLinks(beforeRecordedIncidents(beforeTeamSignups(beforePowerRankings(beforeInfoGraphics(beforeMusic(beforeImages(beforeLineups(beforeDisqualifications(beforePenalties(Map.of(
            1, beforeIncidents("pick_publication_attempts", "pick_publication_snapshots", "team_pick_channel_bindings", "discord_global_config", "discord_post", "site_slugs", "season_car_pool_entries", "season_car_pool_clauses", "season_car_pool_members", "matchday_picks", "matchday_pick_revisions", "matchday_pick_decisions"),
            2, beforeIncidents("pick_publication_attempts", "pick_publication_snapshots", "team_pick_channel_bindings", "site_slugs", "season_car_pool_entries", "season_car_pool_clauses", "season_car_pool_members", "matchday_picks", "matchday_pick_revisions", "matchday_pick_decisions"),
            3, beforeIncidents("pick_publication_attempts", "pick_publication_snapshots", "team_pick_channel_bindings", "season_car_pool_entries", "season_car_pool_clauses", "season_car_pool_members", "matchday_picks", "matchday_pick_revisions", "matchday_pick_decisions"),
            4, beforeIncidents("pick_publication_attempts", "pick_publication_snapshots", "team_pick_channel_bindings", "matchday_picks", "matchday_pick_revisions", "matchday_pick_decisions"),
            5, beforeIncidents("pick_publication_attempts", "pick_publication_snapshots", "team_pick_channel_bindings"),
            6, beforeIncidents("pick_publication_attempts", "pick_publication_snapshots"),
            7, beforeIncidents(),
            8, Set.of("incident_deliveries", "incident_thread_publications", "incident_rulings", "incident_ruling_revisions", "incident_ruling_publications"),
            9, Set.of("incident_thread_publications", "incident_rulings", "incident_ruling_revisions", "incident_ruling_publications"),
            10, Set.of("incident_rulings", "incident_ruling_revisions", "incident_ruling_publications")))))))))))));

    private static Map<Integer, Set<String>> beforeRosterRequests(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < BackupSchema.ROSTER_REQUESTS_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(ROSTER_REQUEST_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeCommunityLinks(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < BackupSchema.COMMUNITY_LINKS_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(COMMUNITY_LINK_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeRecordedIncidents(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < BackupSchema.RECORDED_INCIDENTS_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(RECORDED_INCIDENT_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeTeamSignups(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < BackupSchema.TEAM_SIGNUPS_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(TEAM_SIGNUP_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforePowerRankings(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < org.ctc.backup.schema.PowerRankingBackupValidator.POWER_RANKING_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(POWER_RANKING_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeInfoGraphics(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < org.ctc.backup.schema.InfoGraphicBackupValidator.INFO_GRAPHIC_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(INFO_GRAPHIC_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeMusic(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < org.ctc.backup.schema.MusicTrackBackupValidator.MUSIC_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(MUSIC_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeImages(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < CatalogImageBackupValidator.IMAGE_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(IMAGE_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeLineups(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < org.ctc.backup.schema.LineupArchive.LINEUP_VERSION; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.addAll(LINEUP_TABLES); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforeDisqualifications(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < 16; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.add("race_disqualification_revisions"); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Map<Integer, Set<String>> beforePenalties(Map<Integer, Set<String>> previous) {
        var versions = new LinkedHashMap<Integer, Set<String>>();
        for (int version = 1; version < 13; version++) {
            var absent = new HashSet<>(previous.getOrDefault(version, Set.of()));
            absent.add("race_penalty_revisions"); versions.put(version, Set.copyOf(absent));
        }
        return Map.copyOf(versions);
    }

    private static Set<String> beforeIncidents(String... olderTables) {
        var tables = new HashSet<>(INCIDENT_TABLES);
        tables.addAll(List.of(olderTables));
        return Set.copyOf(tables);
    }

    /** Batch size for the JSON-stream-to-batchUpdate accumulator. */
    private static final int RESTORE_BATCH_SIZE = 500;

    /** Frequency at which {@link RestoreFailureInjector#maybeFailAt(String, int)} fires (production no-op). */
    private static final int FAIL_INJECT_INTERVAL = 50;

    /** Defensive allow-list for native-SQL table-name concatenation (no SQL injection on hard-coded BackupSchema slugs). */
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile("^[a-z_]+$");

    private final AtomicInteger zipOpenCounter = new AtomicInteger(0);

    public int getZipOpenCount() {
        return zipOpenCounter.get();
    }

    private final BackupArchiveService backupArchive;
    private final BackupSchema backupSchema;
    private final List<JpaRepository<?, ?>> allRepositories;
    private final List<EntityRestorer> entityRestorers;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper backupObjectMapper;
    private final RestoreFailureInjector failureInjector;
    private final DataImportAuditService dataImportAuditService;
    private final ApplicationEventPublisher eventPublisher;
    private final BackupExecutedByResolver executedByResolver;
    private final UploadsSwapPreflight uploadsSwapPreflight;
    private final Path stagingDir;
    private final Path importBackupsDir;
    private final Clock clock;
    private final Path uploadsTargetDir;

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * {@code tableName -> JpaRepository} lookup map; populated by {@link #wireRepositoriesByTableName()}.
     *
     * <p>Not final — populated by {@link PostConstruct} after Spring populates {@code allRepositories}.
     */
    private Map<String, JpaRepository<?, ?>> repositoryByTableName;

    /**
     * {@code tableName -> EntityRestorer} lookup map; populated by {@link #wireRestorersByTableName()}.
     */
    private Map<String, EntityRestorer> restorerByTableName;

    /**
     * Explicit constructor — {@code @RequiredArgsConstructor} is incompatible with
     * the {@code @Value} annotations and the {@code @Qualifier} on
     * {@code backupObjectMapper}.
     */
    public BackupImportService(
            BackupArchiveService backupArchive,
            BackupSchema backupSchema,
            List<JpaRepository<?, ?>> allRepositories,
            List<EntityRestorer> entityRestorers,
            JdbcTemplate jdbcTemplate,
            @Qualifier("backupObjectMapper") ObjectMapper backupObjectMapper,
            RestoreFailureInjector failureInjector,
            DataImportAuditService dataImportAuditService,
            ApplicationEventPublisher eventPublisher,
            BackupExecutedByResolver executedByResolver,
            UploadsSwapPreflight uploadsSwapPreflight,
            Clock clock,
            @Value("${app.backup.staging-dir}") String stagingDirRaw,
            @Value("${app.backup.import-backups-dir}") String importBackupsDirRaw,
            @Value("${app.upload-dir}") String uploadDirRaw
    ) {
        this.backupArchive = backupArchive;
        this.backupSchema = backupSchema;
        this.allRepositories = allRepositories;
        this.entityRestorers = entityRestorers;
        this.jdbcTemplate = jdbcTemplate;
        this.backupObjectMapper = backupObjectMapper;
        this.failureInjector = failureInjector;
        this.dataImportAuditService = dataImportAuditService;
        this.eventPublisher = eventPublisher;
        this.executedByResolver = executedByResolver;
        this.uploadsSwapPreflight = uploadsSwapPreflight;
        this.clock = clock;
        this.stagingDir = Paths.get(stagingDirRaw).toAbsolutePath().normalize();
        this.importBackupsDir = Paths.get(importBackupsDirRaw).toAbsolutePath().normalize();
        this.uploadsTargetDir = Paths.get(uploadDirRaw).toAbsolutePath().normalize();
        this.repositoryByTableName = new HashMap<>();
        this.restorerByTableName = new HashMap<>();
    }

    /**
     * Builds the {@code tableName -> JpaRepository} lookup map at startup.
     *
     * <p>Iterates {@link BackupSchema#getExportOrder()} and matches each
     * {@link EntityRef#entityClass()} against the Spring-injected
     * {@code allRepositories} list by extracting the first JPA type argument
     * via {@link GenericTypeResolver#resolveTypeArguments}.
     *
     * @throws IllegalStateException if the resulting map size differs from
     *                               {@code backupSchema.getExportOrder().size()} — fail-fast at startup
     */
    @PostConstruct
    void wireRepositoriesByTableName() {
        Map<Class<?>, JpaRepository<?, ?>> byEntityClass = new HashMap<>();
        for (JpaRepository<?, ?> repo : allRepositories) {
            Class<?>[] typeArgs = GenericTypeResolver.resolveTypeArguments(repo.getClass(), JpaRepository.class);
            if (typeArgs != null && typeArgs.length >= 1) {
                byEntityClass.put(typeArgs[0], repo);
            }
        }

        Map<String, JpaRepository<?, ?>> map = new HashMap<>();
        List<String> missing = new ArrayList<>();
        for (EntityRef ref : backupSchema.getExportOrder()) {
            JpaRepository<?, ?> repo = byEntityClass.get(ref.entityClass());
            if (repo == null) {
                missing.add(ref.tableName());
            } else {
                map.put(ref.tableName(), repo);
            }
        }

        if (map.size() != backupSchema.getExportOrder().size()) {
            throw new IllegalStateException(
                    "BackupImportService bootstrap: expected " + backupSchema.getExportOrder().size()
                    + " repository-to-tableName mappings but built " + map.size()
                    + "; missing tables: " + missing);
        }
        this.repositoryByTableName = map;
        log.info("BackupImportService: wired {} table-to-repository mappings", map.size());
    }

    /**
     * Builds the {@code tableName -> EntityRestorer} lookup map at startup.
     *
     * <p>Iterates the Spring-injected {@code entityRestorers} list (auto-collected
     * {@code @Component} beans) and keys each by {@link EntityRestorer#tableName()}.
     *
     * @throws IllegalStateException if the resulting map size differs from
     *                               {@code backupSchema.getExportOrder().size()} or contains
     *                               unknown table names — fail-fast at startup
     */
    @PostConstruct
    void wireRestorersByTableName() {
        Map<String, EntityRestorer> map = new HashMap<>();
        for (EntityRestorer restorer : entityRestorers) {
            String table = restorer.tableName();
            EntityRestorer prev = map.put(table, restorer);
            if (prev != null) {
                throw new IllegalStateException(
                        "Duplicate EntityRestorer for tableName=" + table
                                + ": " + prev.getClass().getName()
                                + " AND " + restorer.getClass().getName());
            }
        }

        List<String> missing = new ArrayList<>();
        for (EntityRef ref : backupSchema.getExportOrder()) {
            if (!map.containsKey(ref.tableName())) {
                missing.add(ref.tableName());
            }
        }

        if (map.size() != backupSchema.getExportOrder().size() || !missing.isEmpty()) {
            throw new IllegalStateException(
                    "BackupImportService bootstrap: expected " + backupSchema.getExportOrder().size()
                            + " EntityRestorer beans but wired " + map.size()
                            + "; missing tables: " + missing);
        }
        this.restorerByTableName = map;
        log.info("BackupImportService: wired {} table-to-restorer mappings", map.size());
    }

    // =========================================================================
    // Preview surface (public API)
    // =========================================================================

    /**
     * Stores and checks an uploaded archive, and holds no database transaction while it arrives.
     *
     * @param body     the ZIP bytes
     * @param filename the name shown in the preview
     * @return the staging id
     * @throws BackupArchiveException when the body is too large or no backup this version can import; nothing stays on disk then
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UUID receive(InputStream body, String filename) throws IOException {
        Files.createDirectories(stagingDir);
        byte[] header = body.readNBytes(ZIP_MAGIC.length);
        if (!Arrays.equals(header, ZIP_MAGIC)) {
            throw new BackupArchiveException(Reason.NOT_A_ZIP, "File does not look like a ZIP archive (bad magic bytes)");
        }
        UUID stagingId = UUID.randomUUID();
        Path staged = stagingDir.resolve("upload-" + stagingId + ".zip");
        boolean keep = false;
        try {
            try (OutputStream out = Files.newOutputStream(staged, StandardOpenOption.CREATE_NEW)) {
                out.write(header);
                long received = header.length;
                byte[] buffer = new byte[1 << 16];
                for (int read = body.read(buffer); read >= 0; read = body.read(buffer)) {
                    received += read;
                    if (received > backupArchive.maxUploadBytes()) {
                        throw new BackupArchiveException(Reason.TOTAL_TOO_LARGE,
                                "exceeded " + backupArchive.maxUploadBytes() + " uploaded bytes");
                    }
                    out.write(buffer, 0, read);
                }
            }
            Files.writeString(stagingDir.resolve("upload-" + stagingId + ".zip.meta"), filename);
            reparse(stagingId);
            keep = true;
            log.info("Backup upload received: stagingId={}, filename={}", stagingId, sanitize(filename));
            return stagingId;
        } finally {
            if (!keep) {
                deleteStagingFile(stagingId);
            }
        }
    }

    /**
     * Stages a {@link MultipartFile} ZIP upload and returns a preview of its content.
     *
     * <p>Flow:
     * <ol>
     *   <li>Ensure staging directory exists.</li>
     *   <li>ZIP magic-byte sniff — BEFORE any disk write.</li>
     *   <li>Allocate UUID + staging path; transfer the multipart body to disk.</li>
     *   <li>Delegate to {@link #buildPreview} — schema gate fires before any DB read.</li>
     *   <li>On any exception: log WARN, delete staged file in {@code finally}, rethrow.</li>
     * </ol>
     *
     * @param file the uploaded ZIP (multipart body)
     * @return a fully-populated {@link BackupImportPreview}
     * @throws BackupArchiveException for ZIP-structural or schema violations
     * @throws IOException            for I/O failures during staging or parsing
     */
    public BackupImportPreview stage(MultipartFile file) throws BackupArchiveException, IOException {
        log.info("Backup import staging started: originalFilename={}, sizeBytes={}",
                sanitize(file.getOriginalFilename()), file.getSize());

        // Step 1: ensure staging directory exists (idempotent)
        Files.createDirectories(stagingDir);

        // Step 2: ZIP magic-byte sniff — BEFORE any disk write
        byte[] header = readMagic(file);
        if (header.length < 4 || !Arrays.equals(header, ZIP_MAGIC)) {
            throw new BackupArchiveException(Reason.NOT_A_ZIP,
                    "File does not look like a ZIP archive (bad magic bytes)");
        }

        // Step 3: allocate staging path
        UUID stagingId = UUID.randomUUID();
        Path staged = stagingDir.resolve("upload-" + stagingId + ".zip");
        Path metaFile = stagingDir.resolve("upload-" + stagingId + ".zip.meta");

        // Step 4: transfer multipart body to disk + persist original filename for reparse()
        file.transferTo(staged);
        String originalFilename = file.getOriginalFilename();
        if (originalFilename != null) {
            Files.writeString(metaFile, originalFilename, java.nio.charset.StandardCharsets.UTF_8);
        }

        // Step 5: build preview — schema gate fires before any DB read
        boolean keep = false;
        try {
            BackupImportPreview preview = buildPreview(stagingId, staged,
                    originalFilename, file.getSize());
            keep = true;  // success — staging file survives for the confirm step
            return preview;
        } catch (BackupArchiveException | IOException ex) {
            log.warn("Backup import rejected: stagingId={}, reason={}, msg={}",
                    stagingId,
                    ex instanceof BackupArchiveException bae ? bae.reason() : "IO",
                    ex.getMessage());
            throw ex;
        } finally {
            if (!keep) {
                try {
                    Files.deleteIfExists(staged);
                    Files.deleteIfExists(metaFile);
                } catch (IOException ioDel) {
                    log.warn("Failed to delete rejected staging file: {}", staged, ioDel);
                }
            }
        }
    }

    /**
     * Re-reads an already-staged file and returns a fresh {@link BackupImportPreview}.
     *
     * <p>Defense-in-depth: re-runs the full validation chain including the schema gate so that
     * a schema-version bump between preview and execute time is detected at execute time as well.
     * The staging file is NOT deleted on reject.
     *
     * @param stagingId UUID of the staging file (from a previous {@link #stage} call)
     * @return a fresh {@link BackupImportPreview}
     * @throws BackupArchiveException with {@link Reason#MANIFEST_MISSING} when the staging
     *                                file is absent; other reasons per validation chain
     * @throws IOException            for I/O failures during parsing
     */
    public BackupImportPreview reparse(UUID stagingId) throws BackupArchiveException, IOException {
        Path staged = stagingDir.resolve("upload-" + stagingId + ".zip");
        Path metaFile = stagingDir.resolve("upload-" + stagingId + ".zip.meta");
        if (!Files.exists(staged)) {
            // MANIFEST_MISSING is the closest canonical Reason — the staging file is the
            // manifest's container; if it's gone the manifest is gone.
            throw new BackupArchiveException(Reason.MANIFEST_MISSING,
                    "Staging file not found for id=" + stagingId);
        }
        // Restore original filename from sidecar; fall back to staging filename if absent
        // NP: staged.getFileName() cannot return null — staged is a staging file path, never a root.
        // See config/spotbugs-exclude.xml BackupImportService.reparse NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE.
        String originalFilename = Files.exists(metaFile)
                ? Files.readString(metaFile, java.nio.charset.StandardCharsets.UTF_8)
                : staged.getFileName().toString();
        return buildPreview(stagingId, staged, originalFilename, Files.size(staged));
    }

    /**
     * Deletes the staging file for the given {@code stagingId}.
     *
     * <p>Idempotent: calling twice on the same UUID is safe ({@code Files.deleteIfExists}
     * semantics). Never throws — any {@link IOException} is logged at WARN and swallowed.
     * Called from the cancel-button controller; a throw here would mask the user's
     * cancel intent.
     *
     * @param stagingId UUID of the staging file to delete
     */
    public void deleteStagingFile(UUID stagingId) {
        Path staged = stagingDir.resolve("upload-" + stagingId + ".zip");
        Path metaFile = stagingDir.resolve("upload-" + stagingId + ".zip.meta");
        try {
            boolean deleted = Files.deleteIfExists(staged);
            Files.deleteIfExists(metaFile);
            log.info("deleteStagingFile: stagingId={}, deleted={}", stagingId, deleted);
        } catch (IOException e) {
            log.warn("Failed to delete staging file: stagingId={}, path={}", stagingId, staged, e);
        }
    }

    // =========================================================================
    // Execute surface (public API)
    // =========================================================================

    /**
     * Replaces the entire DB content with the contents of the staged backup ZIP, atomically.
     *
     * <p>Single {@code @Transactional(REQUIRED, READ_COMMITTED)} method that owns wipe +
     * restore + uploads extraction + event publish. The post-commit listener consumes
     * {@link BackupImportSucceededEvent} for the move-triple + audit success-row write.
     *
     * <p>On failure: the JPA transaction rolls back (wipe + restore are undone), a
     * {@code success=false} audit row is written via REQUIRES_NEW (survives the outer
     * rollback), the partially-extracted {@code uploads-new/} is cleaned best-effort, and
     * a {@link BackupImportException} carrying the audit-row UUID is thrown so the
     * controller can bind the failure-flash placeholder.
     *
     * @param stagingId UUID of the staged ZIP (from a previous {@link #stage} call)
     * @return a {@link BackupImportResult} carrying the audit-row UUID + restored counts
     * @throws UploadsPreflightFailedException before any DB mutation when the uploads directory
     *                                         cannot be swapped after the commit
     * @throws BackupImportException on any failure (catch-all rollback path)
     */
    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public BackupImportResult execute(UUID stagingId) {
        zipOpenCounter.set(0);
        log.info("Backup import execute started: stagingId={}", stagingId);

        UUID auditUuid = UUID.randomUUID();

        // Stage file lookup (same shape as reparse())
        Path staged = stagingDir.resolve("upload-" + stagingId + ".zip");
        Path metaFile = stagingDir.resolve("upload-" + stagingId + ".zip.meta");
        if (!Files.exists(staged)) {
            BackupArchiveException missing = new BackupArchiveException(Reason.MANIFEST_MISSING,
                    "Staging file not found for id=" + stagingId);
            log.error("Import failed for staging-id {}: {}", stagingId, missing.getMessage(), missing);
            boolean auditWritten = tryRecordFailure(auditUuid, /* schemaVersion */ 0,
                    /* sourceFilename */ stagingId.toString(),
                    Map.of(), Map.of());
            throw new BackupImportException(auditUuid, auditWritten, missing);
        }

        // Shared by the auto-backup ZIP (Step 0.5) and the uploads-old/ sibling (AFTER_COMMIT listener).
        Instant importStart = clock.instant();
        Path importBackupDir = importBackupsDir.resolve(recoveryDirName(importStart, auditUuid));
        // Target ZIP for the pre-import auto-backup (runs BEFORE any DB mutation).
        Path autoBackupZip = importBackupDir.resolve("auto-backup-before-import.zip");

        // NP: staged.getFileName() cannot return null — staged is a path to a staging file,
        // never a root path. See config/spotbugs-exclude.xml BackupImportService.execute entry.
        String sourceFilename;
        try {
            sourceFilename = Files.exists(metaFile)
                    ? Files.readString(metaFile, java.nio.charset.StandardCharsets.UTF_8)
                    : staged.getFileName().toString();
        } catch (IOException ioe) {
            // Make the meta-read failure explicit in the audit row so the operator can tell
            // "no .meta file ever existed" (the Files.exists branch above) apart from "the
            // .meta file was corrupted / unreadable" (this branch). Falling back to the
            // staging UUID-filename silently lost the user-friendly upload name.
            sourceFilename = "<filename-unavailable: meta-read-failed-" + stagingId + ">";
            log.error("Staging .meta sidecar corrupted for id={} — original filename lost",
                    stagingId, ioe);
        }

        Path uploadsNewDir = importBackupDir.resolve("uploads-new");

        Map<String, Long> wipedCounts = new LinkedHashMap<>();
        Map<String, Long> restoredCounts = new LinkedHashMap<>();
        int schemaVersion = 0;
        boolean ownsImportBackupDir = false;

        try {
            // Step 0: manifest re-read (schemaVersion validation is implicit — readManifest
            // does not gate, but the value is the integer from the staged ZIP; the
            // controller path always invokes reparse() first which already gates via
            // buildPreview).
            BackupManifest manifest = backupArchive.readManifest(staged);
            schemaVersion = manifest.schemaVersion();
            backupArchive.assertEntryLimits(staged);
            assertDataMatchesManifest(staged, manifest);

            Files.createDirectories(importBackupsDir);
            Files.createDirectory(importBackupDir);  // fails rather than sharing a directory with another import
            ownsImportBackupDir = true;
            try {
                uploadsSwapPreflight.check(uploadsTargetDir, importBackupDir);
            } catch (UploadsSwapPreflightException preflightEx) {
                log.error("Uploads swap preflight failed for staging-id {} — aborting import: {}",
                        stagingId, preflightEx.getMessage());
                tryDeleteEmptyDir(importBackupDir);
                boolean auditWritten = tryRecordFailure(auditUuid, schemaVersion,
                        sourceFilename, Map.of(), Map.of());
                throw new UploadsPreflightFailedException(auditUuid, auditWritten, preflightEx);
            }

            // Step 0.5: pre-import auto-backup.
            // Runs INSIDE the outer @Transactional(REQUIRED, READ_COMMITTED) — the read-only
            // BackupArchiveService.writeZip(...) joins this tx (no-op read-only join).
            // If the write fails, NO DB mutation has occurred yet; the outer tx rolls back as
            // a no-op. A distinct AutoBackupBeforeImportException is thrown so the controller
            // can flash a semantically correct "no DB changes" message.
            try {
                try (OutputStream out = Files.newOutputStream(autoBackupZip,
                        StandardOpenOption.CREATE_NEW)) {
                    backupArchive.writeZip(out, importStart);
                }
            } catch (IOException | RuntimeException autoExportEx) {
                tryDeletePartialAutoBackup(autoBackupZip);  // best-effort cleanup, never throws
                log.error("Auto-backup-before-import failed for staging-id {} — aborting import",
                        stagingId, autoExportEx);
                boolean auditWritten = tryRecordFailure(auditUuid, schemaVersion,
                        sourceFilename, Map.of(), Map.of());  // empty count maps (no DB mutation)
                throw new AutoBackupBeforeImportException(auditUuid, auditWritten, autoExportEx);
            }

            // Step 1: wipe (3 self-FK NULLs + native DELETE in reverse export order + flush/clear)
            wipeAllTables(wipedCounts);

            // Step 2: extract staged uploads BEFORE restore so a restore failure leaves
            // the FS staging area visible for forensic inspection but the catch-block still
            // best-effort cleans uploads-new/. importBackupDir was already created in Step 0.5,
            // so only the uploadsNewDir sibling needs creation.
            Files.createDirectories(uploadsNewDir);
            backupArchive.extractUploadsTo(staged, uploadsNewDir);

            restoreAll(staged, restoredCounts, schemaVersion);

            // Step 4: publish the success event as the LAST statement inside the try block.
            // Spring's TransactionalEventListener(phase=AFTER_COMMIT) buffers delivery until
            // the outer @Transactional method commits.
            String executedBy = executedByResolver.resolve(null);
            long totalRestored = restoredCounts.values().stream().mapToLong(Long::longValue).sum();
            // entityCount documents "entities that contributed rows" — filter to non-zero
            // counts so the success flash ("across N tables") tells the truth on partial
            // imports instead of always reporting the iteration count.
            int entityCount = (int) restoredCounts.values().stream().filter(c -> c > 0).count();

            // Unmodifiable LinkedHashMap copies preserve export-order on the audit-row JSON
            // columns; Map.copyOf returns a hash-table-backed ImmutableCollections.MapN that
            // strips insertion order — defeating the explicit LinkedHashMap ordering above.
            eventPublisher.publishEvent(new BackupImportSucceededEvent(
                    stagingId,
                    auditUuid,
                    importBackupDir,
                    uploadsTargetDir,
                    uploadsNewDir,
                    schemaVersion,
                    Collections.unmodifiableMap(new LinkedHashMap<>(wipedCounts)),
                    Collections.unmodifiableMap(new LinkedHashMap<>(restoredCounts)),
                    sourceFilename,
                    executedBy));

            log.info("Backup import execute completed: stagingId={}, auditUuid={}, "
                            + "restoredTotal={}, entityCount={}",
                    stagingId, auditUuid, totalRestored, entityCount);

            return new BackupImportResult(auditUuid, totalRestored, entityCount);
        } catch (Throwable t) {
            // Catch Throwable (not Exception) so an OutOfMemoryError or similar JVM-fatal
            // Error during the 1000-row restore still gets an audit row written via
            // REQUIRES_NEW before propagating. Spring's @Transactional rollback fires on
            // Error by default; the JVM-fatal contract is preserved by re-throwing Error
            // unchanged. The preflight and auto-backup exceptions are rethrown unchanged — both
            // already recorded their own audit row before any DB mutation, and wrapping
            // it here would shadow the subclass-specific controller catch (superclass-first
            // exception matching).
            if (t instanceof AutoBackupBeforeImportException || t instanceof UploadsPreflightFailedException) {
                throw (BackupImportException) t;
            }
            log.error("Import failed for staging-id {}: ", stagingId, t);
            boolean auditWritten = tryRecordFailure(auditUuid, schemaVersion, sourceFilename,
                    wipedCounts, restoredCounts);
            if (ownsImportBackupDir) {
                tryCleanupUploadsNew(uploadsNewDir);
            }
            if (t instanceof Error err) {
                throw err;
            }
            throw new BackupImportException(auditUuid, auditWritten, t);
        }
    }

    // =========================================================================
    // Private helpers — wipe / restore / housekeeping
    // =========================================================================

    /**
     * Wipes every table in {@link BackupSchema#getExportOrder()} reverse order.
     *
     * <p>Step 0: NULL the 4 self-FK columns so the FK-reverse DELETE loop is safe
     * regardless of FK direction:
     * <ul>
     *   <li>{@code teams.parent_team_id} — sub-team → parent self-FK.</li>
     *   <li>{@code season_teams.successor_season_team_id} — successor self-FK.</li>
     *   <li>{@code playoff_matchups.next_matchup_id} and {@code loser_next_matchup_id} — bracket-progression self-FKs.</li>
     * </ul>
     *
     * <p>Step 1: forward iteration over {@code getExportOrder().reversed()}, issuing
     * {@code DELETE FROM <table>} via {@link EntityManager#createNativeQuery(String)}. The
     * table name comes from {@link EntityRef#tableName()} (which derives from the JPA
     * {@code @Table(name=...)} annotation on the entity class) — defensively re-validated
     * against {@link #SAFE_TABLE_NAME} before concatenation.
     *
     * <p>Step 2: {@link EntityManager#flush()} + {@link EntityManager#clear()} drops the L1
     * cache so downstream native restore queries don't see stale managed entities.
     *
     * @param wipedCounts out-parameter map filled with {tableName → rows-deleted}
     */
    void wipeAllTables(Map<String, Long> wipedCounts) {
        // 4 self-FK pre-step NULLs (teams.parent_team_id, season_teams.successor, playoff_matchups.next)
        entityManager.createNativeQuery("UPDATE teams SET parent_team_id = NULL").executeUpdate();
        entityManager.createNativeQuery("UPDATE season_teams SET successor_season_team_id = NULL").executeUpdate();
        entityManager.createNativeQuery("UPDATE playoff_matchups SET next_matchup_id = NULL, loser_next_matchup_id = NULL").executeUpdate();

        List<EntityRef> wipeOrder = backupSchema.getExportOrder().reversed();
        for (EntityRef ref : wipeOrder) {
            String table = ref.tableName();
            validateTableName(table);
            int rows = entityManager.createNativeQuery("DELETE FROM " + table).executeUpdate();
            wipedCounts.put(table, (long) rows);
        }

        entityManager.flush();
        entityManager.clear();
        log.info("Wipe completed: {} tables, total rows deleted={}", wipedCounts.size(),
                wipedCounts.values().stream().mapToLong(Long::longValue).sum());
    }

    /**
     * Restores every table from the staged ZIP via {@code JdbcTemplate.batchUpdate} through
     * the per-entity {@link EntityRestorer} beans.
     *
     * <p>For each {@link EntityRef} in {@link BackupSchema#getExportOrder()} (forward), opens
     * the {@code data/<slug>.json} ZIP entry, parses it with a Jackson {@link JsonParser},
     * accumulates {@link JsonNode} rows into a batch of {@link #RESTORE_BATCH_SIZE}, and
     * delegates to {@link EntityRestorer#restore(List, JdbcTemplate)} per batch. Calls
     * {@link RestoreFailureInjector#maybeFailAt(String, int)} every
     * {@link #FAIL_INJECT_INTERVAL} rows (production no-op; tests inject failures via the
     * {@code FailAtTableInjector} bean).
     *
     * @param staged          path to the staged ZIP
     * @param restoredCounts  out-parameter map filled with {tableName → rows-restored}
     * @throws IOException on ZIP / JSON parse failure (caller catches and rolls back)
     */
    void restoreAll(Path staged, Map<String, Long> restoredCounts) throws IOException {
        restoreAll(staged, restoredCounts, BackupSchema.SCHEMA_VERSION);
    }

    private void restoreAll(Path staged, Map<String, Long> restoredCounts, int schemaVersion) throws IOException {
        // Open the ZIP exactly once (random-access ZipFile) instead of re-opening a
        // ZipInputStream per entity (re-scanning from the start every time). This
        // eliminates the on-Windows race where the listener's cleanup can hit the same
        // staging file while a JVM-internal ZipInputStream lifecycle is still settling,
        // and is a meaningful perf win on multi-entity fixtures.
        zipOpenCounter.incrementAndGet();
        long[] inflatedBytes = new long[]{0L};
        try (ZipFile zf = new ZipFile(staged.toFile())) {
            for (EntityRef ref : backupSchema.getExportOrder()) {
                String table = ref.tableName();
                EntityRestorer restorer = restorerByTableName.get(table);
                if (restorer == null) {
                    throw new IllegalStateException("No EntityRestorer wired for tableName=" + table);
                }
                long restored = restoreOneTable(zf, ref, restorer, inflatedBytes, schemaVersion);
                restoredCounts.put(table, restored);
                if (inflatedBytes[0] > backupArchive.maxTotalBytes()) {
                    throw new BackupArchiveException(Reason.TOTAL_TOO_LARGE,
                            "exceeded " + backupArchive.maxTotalBytes() + " bytes");
                }
            }
        }
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            V56__DistinctPlayoffLegLabels.relabel(connection);
            // Later archives come from a database that is merged already, and rankings of a merged matchday would be lost.
            if (schemaVersion < org.ctc.backup.schema.PowerRankingBackupValidator.POWER_RANKING_VERSION) V60__OneMatchdayPerPhase.merge(connection);
            V62__RacesInsteadOfLegs.rename(connection);
            V63__SingleRacesWithoutNumber.shorten(connection);
            if (schemaVersion < org.ctc.backup.schema.HomeSideArchive.ALIGNED_RACES_VERSION) V68__PlayoffHomeRaces.align(connection);
            V71__PlacementRoundNames.rename(connection);
            if (schemaVersion < BackupSchema.COMMUNITY_LINKS_VERSION) V74__CommunityLinks.insertLinks(connection);
            return null;
        });
        log.info("Restore completed: {} tables, total rows restored={}", restoredCounts.size(),
                restoredCounts.values().stream().mapToLong(Long::longValue).sum());
    }

    private static JsonNode normalizeRestorableRow(int version, String table, JsonNode row) {
        row = org.ctc.backup.schema.SeasonDocumentArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.TieBreakArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.LineupArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.LobbyRulesArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.DisqualificationArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.RaceOutcomeArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.HomeSelectionArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.NotPlayedArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.HomeSideArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.BroadcastArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.RosterStateArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.DriverAccountArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.PickWindowArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.TrackEnvironmentArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.RaceStartArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.LineupPsnIdArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.PlacementBracketArchive.normalize(version, table, row);
        row = org.ctc.backup.schema.RaceDistanceArchive.normalize(version, table, row);
        return org.ctc.backup.schema.TrackShortNameArchive.normalize(version, table, row);
    }

    /**
     * Restores a single entity's {@code data/<slug>.json} ZIP entry by streaming the JSON
     * array with a Jackson {@link JsonParser}, accumulating batches of
     * {@link #RESTORE_BATCH_SIZE} rows, and delegating to
     * {@link EntityRestorer#restore(List, JdbcTemplate)} per batch. Rows that reference another row
     * of the same table are completed after the last batch.
     *
     * <p>Takes an open {@link ZipFile} so the caller can resolve the entry by name via
     * the random-access {@link ZipFile#getEntry(String)} lookup, then stream the JSON
     * through {@link ZipFile#getInputStream(ZipEntry)} — no per-entity rescan.
     */
    private long restoreOneTable(ZipFile zf, EntityRef ref, EntityRestorer restorer, long[] inflatedBytes, int schemaVersion)
            throws IOException {
        String entryPath = ref.fileName();
        // CodeQL FP: java/path-injection — assertEntrySafe + PathTraversalGuard.assertWithin defense not traceable; see docs/security/sast-acceptance.md
        ZipEntry entry = zf.getEntry(entryPath);
        if (entry == null) {
            // Only tables an older schema never exported get here; assertDataMatchesManifest rejects the rest.
            log.info("Backup ZIP has no data entry for table={} (entryPath={})", ref.tableName(), entryPath);
            return 0;
        }
        List<JsonNode> batch = new ArrayList<>(RESTORE_BATCH_SIZE);
        List<JsonNode> referencing = new ArrayList<>();
        List<String> selfReferences = restorer.selfReferenceFields();
        long[] rowIndex = {0L};
        long totalRows = readRows(zf, entry, inflatedBytes, row -> {
            JsonNode normalized = normalizeRestorableRow(schemaVersion, ref.tableName(), row);
            batch.add(normalized);
            if (selfReferences.stream().anyMatch(normalized::hasNonNull)) referencing.add(normalized);
            rowIndex[0]++;
            if (rowIndex[0] % FAIL_INJECT_INTERVAL == 0) {
                failureInjector.maybeFailAt(ref.tableName(), (int) rowIndex[0]);
            }
            if (batch.size() >= RESTORE_BATCH_SIZE) {
                restorer.restore(batch, jdbcTemplate);
                batch.clear();
            }
        });
        if (!batch.isEmpty()) {
            restorer.restore(batch, jdbcTemplate);
        }
        if (!referencing.isEmpty()) {
            restorer.restoreSelfReferences(referencing, jdbcTemplate);
        }
        return totalRows;
    }

    private static Set<String> archivedUploads(ZipFile zf) {
        var names = new HashSet<String>();
        zf.stream().filter(entry -> !entry.isDirectory() && entry.getName().startsWith("uploads/")).forEach(entry -> names.add(entry.getName()));
        return names;
    }

    /**
     * Counts the rows {@link #restoreAll} would restore, through the same entry lookup and parse loop,
     * so the manifest check cannot pass on bytes the restore never reads.
     */
    private void validateRestorableRows(Path staged, BackupManifest manifest) throws BackupArchiveException {
        var activeSeasonValidator = new org.ctc.backup.schema.ActiveSeasonBackupValidator();
        var pickWindows = new org.ctc.backup.schema.PickWindowBackupValidator();
        var lobbyRulesValidator = new org.ctc.backup.schema.LobbyRulesBackupValidator();
        var walkoverValidator = new org.ctc.backup.schema.MatchWalkoverBackupValidator();
        var tieBreakValidator = new org.ctc.backup.schema.TieBreakBackupValidator();
        var penaltyValidator = new org.ctc.backup.schema.RacePenaltyBackupValidator(manifest.schemaVersion());
        var disqualificationValidator = new org.ctc.backup.schema.DisqualificationBackupValidator(manifest.schemaVersion());
        var poolValidator = new org.ctc.backup.schema.CarPoolBackupValidator(manifest.schemaVersion());
        var pickValidator = new org.ctc.backup.schema.PickBackupValidator(manifest.schemaVersion());
        var incidentValidator = new org.ctc.backup.schema.IncidentBackupValidator(manifest.schemaVersion());
        var lineupValidator = new org.ctc.backup.schema.LineupBackupValidator(manifest.schemaVersion());
        var infoGraphicValidator = new org.ctc.backup.schema.InfoGraphicBackupValidator(manifest.schemaVersion());
        var powerRankingValidator = new org.ctc.backup.schema.PowerRankingBackupValidator(manifest.schemaVersion());
        var recordedIncidentValidator = new org.ctc.backup.schema.RecordedIncidentBackupValidator(manifest.schemaVersion());
        var communityLinkValidator = new org.ctc.backup.schema.CommunityLinkBackupValidator(manifest.schemaVersion());
        var rosterRequestValidator = new org.ctc.backup.schema.RosterRequestBackupValidator(manifest.schemaVersion());
        var driverAccountValidator = new org.ctc.backup.schema.DriverAccountBackupValidator(manifest.schemaVersion());
        Map<String, Long> counts = new LinkedHashMap<>();
        long[] inflatedBytes = {0L};
        try (ZipFile zf = new ZipFile(staged.toFile())) {
            var imageValidator = new CatalogImageBackupValidator(manifest.schemaVersion(), archivedUploads(zf));
            var musicValidator = new org.ctc.backup.schema.MusicTrackBackupValidator(manifest.schemaVersion(), archivedUploads(zf));
            var signupValidator = new org.ctc.backup.schema.SignupBackupValidator(manifest.schemaVersion(), archivedUploads(zf), clock.instant());
            for (EntityRef ref : backupSchema.getExportOrder()) {
                // CodeQL FP: java/path-injection — assertEntrySafe + PathTraversalGuard.assertWithin defense not traceable; see docs/security/sast-acceptance.md
                ZipEntry entry = zf.getEntry(ref.fileName());
                if (entry != null) {
                    counts.put(ref.tableName(), readRows(zf, entry, inflatedBytes, row -> {
                        row = normalizeRestorableRow(manifest.schemaVersion(), ref.tableName(), row);
                        lobbyRulesValidator.accept(ref.tableName(), row);
                        activeSeasonValidator.accept(ref.tableName(), row);
                        pickWindows.accept(ref.tableName(), row);
                        walkoverValidator.accept(ref.tableName(), row);
                        tieBreakValidator.accept(ref.tableName(), row);
                        penaltyValidator.accept(ref.tableName(), row);
                        disqualificationValidator.accept(ref.tableName(), row);
                        poolValidator.accept(ref.tableName(), row);
                        pickValidator.accept(ref.tableName(), row);
                        incidentValidator.accept(ref.tableName(), row);
                        lineupValidator.accept(ref.tableName(), row);
                        imageValidator.accept(ref.tableName(), row);
                        musicValidator.accept(ref.tableName(), row);
                        infoGraphicValidator.accept(ref.tableName(), row);
                        powerRankingValidator.accept(ref.tableName(), row);
                        signupValidator.accept(ref.tableName(), row);
                        recordedIncidentValidator.accept(ref.tableName(), row);
                        communityLinkValidator.accept(ref.tableName(), row);
                        rosterRequestValidator.accept(ref.tableName(), row);
                        driverAccountValidator.accept(ref.tableName(), row);
                    }));
                }
            }
            pickWindows.validate();
            walkoverValidator.validate();
            tieBreakValidator.validate();
            penaltyValidator.validate();
            disqualificationValidator.validate();
            poolValidator.validate();
            assertRowCountsMatchManifest(counts, manifest);
            lobbyRulesValidator.validate();
            pickValidator.validate();
            incidentValidator.validate();
            lineupValidator.validate();
            imageValidator.validate();
            musicValidator.validate();
            infoGraphicValidator.validate();
        } catch (BackupArchiveException ex) {
            throw ex;
        } catch (org.ctc.backup.schema.ActiveSeasonBackupValidator.ValidationException ex) {
            throw new BackupArchiveException(Reason.DATA_MISMATCH, ex.getMessage(), ex);
        } catch (org.ctc.backup.schema.PickBackupValidator.ValidationException ex) {
            throw new BackupArchiveException(Reason.DATA_MISMATCH, ex.getMessage(), ex);
        } catch (org.ctc.backup.schema.IncidentBackupValidator.ValidationException ex) {
            throw new BackupArchiveException(Reason.DATA_MISMATCH, ex.getMessage(), ex);
        } catch (IllegalArgumentException ex) {
            throw new BackupArchiveException(Reason.DATA_MISMATCH, "Invalid archive data: " + ex.getMessage(), ex);
        } catch (IOException ex) {
            throw new BackupArchiveException(Reason.MANIFEST_INVALID, "ZIP read failure", ex);
        }
    }

    /** Streams the JSON array of {@code entry} and hands each top-level object to {@code onRow}. */
    private long readRows(ZipFile zf, ZipEntry entry, long[] inflatedBytes, Consumer<JsonNode> onRow)
            throws IOException {
        long totalRows = 0;
        try (InputStream entryStream = new LimitedInputStream(zf.getInputStream(entry),
                BackupImportLimits.MAX_ENTRY_BYTES, bytes -> inflatedBytes[0] += bytes)) {
            JsonParser parser = backupObjectMapper.getFactory().createParser(entryStream);
            parser.disable(JsonParser.Feature.AUTO_CLOSE_SOURCE);
            try {
                if (parser.nextToken() != JsonToken.START_ARRAY) {
                    throw new BackupArchiveException(Reason.MANIFEST_INVALID,
                            "data file is not a JSON array: " + entry.getName());
                }
                JsonToken tok;
                while ((tok = parser.nextToken()) != null && tok != JsonToken.END_ARRAY) {
                    if (tok == JsonToken.START_OBJECT) {
                        onRow.accept(backupObjectMapper.readTree(parser));
                        totalRows++;
                    }
                }
            } finally {
                parser.close();
            }
        }
        return totalRows;
    }

    /**
     * Defensively asserts that a table name only contains lowercase letters and underscores
     * before native-SQL concatenation. {@link BackupSchema#getExportOrder()} returns names
     * read from JPA {@code @Table(name=...)} annotations on hard-coded entity classes — there
     * is no realistic SQL-injection vector here, but a malformed annotation should fail loud
     * rather than execute arbitrary native SQL.
     */
    private static void validateTableName(String tableName) {
        if (tableName == null || !SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalStateException("Refusing native-SQL concat for unsafe table name: " + tableName);
        }
    }

    /**
     * Best-effort REQUIRES_NEW audit-row write on the failure path. Logs at ERROR if the
     * audit write itself fails (rare double-failure) but does not throw — the original
     * cause must propagate to the caller via {@link BackupImportException}.
     *
     * @return {@code true} when the audit row was persisted; {@code false} on the
     *         double-failure path (controller flash adjusts wording so the operator
     *         knows no row exists to query)
     */
    private boolean tryRecordFailure(UUID auditUuid, int schemaVersion, String sourceFilename,
            Map<String, Long> wipedCounts, Map<String, Long> restoredCounts) {
        try {
            dataImportAuditService.recordResult(
                    auditUuid,
                    /* executedByCaller */ null,
                    schemaVersion,
                    wipedCounts == null ? Map.of() : wipedCounts,
                    restoredCounts == null ? Map.of() : restoredCounts,
                    sourceFilename,
                    /* success */ false);
            return true;
        } catch (Exception auditEx) {
            log.error("Audit-row write ALSO failed for auditUuid={} — manual reconciliation required",
                    auditUuid, auditEx);
            return false;
        }
    }

    /**
     * Best-effort partial-ZIP cleanup on auto-backup failure. Never throws.
     *
     * <p>Calls {@link Files#deleteIfExists(Path)} inside a try-catch that logs at WARN on failure
     * but does not propagate. Windows file-locking semantics may prevent deletion when the
     * ZipOutputStream handle was not fully closed; the operator can clean up manually via
     * {@code rm -rf data/.import-backups/<ts>/}.
     *
     * @param target path to the partial auto-backup ZIP (may be {@code null})
     */
    /** {@code <second>-<first 8 chars of the audit id>}, sortable and unique per import. */
    static String recoveryDirName(Instant importStart, UUID auditUuid) {
        return importStart.truncatedTo(ChronoUnit.SECONDS).toString().replace(":", "-")
                + "-" + auditUuid.toString().substring(0, 8);
    }

    private static void tryDeletePartialAutoBackup(Path target) {
        if (target == null) {
            return;
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException io) {
            log.warn("Failed to delete partial auto-backup ZIP {}", target, io);
        }
    }

    private static void tryDeleteEmptyDir(Path dir) {
        try {
            Files.deleteIfExists(dir);
        } catch (IOException io) {
            log.warn("Could not remove import backup directory {}: {}", dir, io.getMessage());
        }
    }

    /**
     * Best-effort cleanup of the partially-extracted {@code uploads-new/} directory on
     * the failure path — delete on rollback.
     */
    private static void tryCleanupUploadsNew(Path uploadsNewDir) {
        if (uploadsNewDir == null || !Files.exists(uploadsNewDir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(uploadsNewDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException io) {
                    log.warn("Failed to delete {} during uploads-new cleanup", p, io);
                }
            });
        } catch (IOException io) {
            log.warn("Failed to walk uploads-new for cleanup: {}", uploadsNewDir, io);
        }
    }

    // =========================================================================
    // Private helpers — preview-side
    // =========================================================================

    /**
     * Core preview builder — shared by {@link #stage} and {@link #reparse}.
     *
     * <p>Step order (schema gate BEFORE any DB read):
     * <ol>
     *   <li>Read and deserialize the manifest (includes ZIP hardening).</li>
     *   <li>Schema-version gate — throws {@link Reason#SCHEMA_MISMATCH} if versions differ,
     *       BEFORE any per-repository {@code repo.count()} calls.</li>
     *   <li>Count upload files.</li>
     *   <li>Build per-entity {@link EntityRowCount} cards via {@code repo.count()} +
     *       {@code manifest.tableCounts()}.</li>
     *   <li>Assemble and return {@link BackupImportPreview}.</li>
     * </ol>
     */
    private BackupImportPreview buildPreview(UUID stagingId, Path staged,
            String originalFilename, long fileSizeBytes) throws BackupArchiveException, IOException {

        // Step 1: read and deserialize manifest (includes all hardening checks)
        BackupManifest manifest = backupArchive.readManifest(staged);
        backupArchive.assertEntryLimits(staged);

        // Step 2: schema-version gate — BEFORE any DB read
        int backupVersion = manifest.schemaVersion();
        int currentVersion = BackupSchema.SCHEMA_VERSION;
        if (!SUPPORTED_SCHEMA_VERSIONS.contains(backupVersion)) {
            throw new BackupArchiveException(Reason.SCHEMA_MISMATCH,
                    String.format("Schema version %d not supported (accepted: %s). Cannot import.",
                            backupVersion, SUPPORTED_SCHEMA_VERSIONS));
        }

        assertDataMatchesManifest(staged, manifest);

        // Step 3: count upload files
        int uploadFileCount = backupArchive.countUploadFiles(staged);

        // Step 4: build one entity card per BackupSchema.getExportOrder() entry
        List<EntityRowCount> entityCounts = new ArrayList<>();
        for (EntityRef ref : backupSchema.getExportOrder()) {
            JpaRepository<?, ?> repo = repositoryByTableName.get(ref.tableName());
            if (repo == null) {
                throw new IllegalStateException("No repository wired for tableName=" + ref.tableName());
            }
            long currentRows = repo.count();
            long importedRows = manifest.tableCounts().getOrDefault(ref.tableName(), 0L);
            String humanLabel = toHumanLabel(ref.tableName());
            entityCounts.add(new EntityRowCount(ref.tableName(), humanLabel, currentRows, importedRows));
        }

        // Step 5: aggregate totals
        long totalImportedRows = entityCounts.stream()
                .mapToLong(EntityRowCount::importedRows)
                .sum();
        boolean schemaMatches = backupVersion == currentVersion;

        log.info("Backup import staged successfully: stagingId={}, schemaVersion={}, " +
                "entityCount={}, uploadFileCount={}, totalImportedRows={}",
                stagingId, backupVersion, entityCounts.size(), uploadFileCount, totalImportedRows);

        return new BackupImportPreview(stagingId, originalFilename, fileSizeBytes,
                backupVersion, currentVersion, schemaMatches, entityCounts,
                uploadFileCount, totalImportedRows);
    }

    /**
     * Rejects an archive whose data files do not carry exactly the rows its manifest announces,
     * so a stripped or tampered backup never reaches the wipe.
     */
    private void assertDataMatchesManifest(Path staged, BackupManifest manifest) throws BackupArchiveException {
        if (!SUPPORTED_SCHEMA_VERSIONS.contains(manifest.schemaVersion())) {
            throw new BackupArchiveException(Reason.SCHEMA_MISMATCH,
                    "Schema version " + manifest.schemaVersion() + " not supported (accepted: " + SUPPORTED_SCHEMA_VERSIONS + "). Cannot import.");
        }
        validateRestorableRows(staged, manifest);
    }

    private void assertRowCountsMatchManifest(Map<String, Long> actualCounts, BackupManifest manifest) {
        Set<String> absentInSchema = TABLES_ABSENT_IN_SCHEMA.getOrDefault(manifest.schemaVersion(), Set.of());
        List<String> problems = new ArrayList<>();
        for (EntityRef ref : backupSchema.getExportOrder()) {
            String table = ref.tableName();
            long announced = manifest.tableCounts().getOrDefault(table, 0L);
            Long actual = actualCounts.get(table);
            if (actual == null) {
                if (!absentInSchema.contains(table) || announced != 0) {
                    problems.add(table + ": data file missing");
                }
            } else if (actual != announced) {
                problems.add(table + ": manifest announces " + announced + " rows, data file has " + actual);
            }
        }
        if (!problems.isEmpty()) {
            throw new BackupArchiveException(Reason.DATA_MISMATCH,
                    "Backup data does not match its manifest: " + String.join("; ", problems));
        }
    }

    /**
     * Reads the first 4 bytes of the multipart file via a fresh {@code InputStream}.
     *
     * <p>Explicitly closes the stream so Spring's {@code StandardMultipartFile}
     * (buffered-to-disk implementation) can hand out a fresh stream on the next call without
     * resource-leak warnings.
     */
    private byte[] readMagic(MultipartFile file) throws IOException {
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(4);
        }
    }

    /**
     * Converts a snake_case table name to a human-readable label.
     *
     * <p>Examples: {@code "season_phases"} → {@code "Season Phases"},
     * {@code "race_lineups"} → {@code "Race Lineups"}.
     *
     * @param tableName the snake_case table name; empty string returns empty string
     * @return capitalized words joined by spaces
     */
    static String toHumanLabel(String tableName) {
        if (tableName == null || tableName.isEmpty()) {
            return "";
        }
        return Arrays.stream(tableName.split("_"))
                .map(t -> Character.toUpperCase(t.charAt(0)) + t.substring(1))
                .collect(Collectors.joining(" "));
    }
}
