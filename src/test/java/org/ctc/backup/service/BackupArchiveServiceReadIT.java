package org.ctc.backup.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.ctc.admin.TestDataService;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.backup.exception.BackupArchiveException.Reason;
import org.ctc.backup.schema.BackupManifest;
import org.ctc.backup.schema.BackupSchema;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies that {@link BackupArchiveService#readManifest(Path)} reads an export and rejects a missing or
 * malformed manifest.
 *
 * <p>Class is NOT {@code @Transactional} — the production
 * {@code @Transactional(readOnly = true)} on {@link BackupArchiveService} provides the
 * Hibernate session for the {@code writeZip()} call; a test-level transaction would
 * silently mask a regression that removed the production annotation.
 */
@CtcDevSpringBootContext
@Tag("integration")
class BackupArchiveServiceReadIT {

    @Autowired
    private BackupArchiveService archiveService;

    @Autowired
    @Qualifier("backupObjectMapper")
    private ObjectMapper backupObjectMapper;

    @Autowired
    private TestDataService testDataService;

    @TempDir
    Path tempDir;

    @BeforeEach
    void ensureDevFixturePresent() {
        testDataService.seed();
    }

    // -------------------------------------------------------------------------
    // Test 1 — round-trip: Phase-73 export → readManifest → schemaVersion == 1
    // -------------------------------------------------------------------------

    @Test
    void givenPhase73Export_whenReadManifest_thenSchemaVersionEqualsOne() throws Exception {
        // given
        Path zipPath = writePhase73Export();

        // when
        BackupManifest manifest = archiveService.readManifest(zipPath);

        // then
        assertThat(manifest.schemaVersion())
                .as("schemaVersion must equal BackupSchema.SCHEMA_VERSION (== 1) — D-14 round-trip")
                .isEqualTo(BackupSchema.SCHEMA_VERSION);
        assertThat(manifest.appVersion())
                .as("appVersion must be populated by the export pipeline")
                .isNotBlank();
        assertThat(manifest.exportDate())
                .as("exportDate must be a non-null Instant")
                .isNotNull();
        assertThat(manifest.tableCounts())
                .as("tableCounts must not be empty — dev fixture seeds data")
                .isNotEmpty();
    }

    // -------------------------------------------------------------------------
    // Test 2 — manifest not first → MANIFEST_MISSING
    // -------------------------------------------------------------------------

    @Test
    void givenManifestNotFirst_whenReadManifest_thenThrowsManifestMissing() throws Exception {
        // given
        // Entry 0 is a data file, entry 1 is manifest.json — violates manifest-first contract.
        Path zipPath = tempDir.resolve("manifest-not-first.zip");
        writeProgrammaticZip(zipPath,
                new ZipFixture("data/foo.json", "[]".getBytes(StandardCharsets.UTF_8), null),
                new ZipFixture("manifest.json", minimalManifestJson(), null)
        );

        // when / then
        assertThatThrownBy(() -> archiveService.readManifest(zipPath))
                .as("first entry is not manifest.json — must throw MANIFEST_MISSING (D-14)")
                .isInstanceOf(BackupArchiveException.class)
                .extracting("reason")
                .isEqualTo(Reason.MANIFEST_MISSING);
    }

    // -------------------------------------------------------------------------
    // Test 3 — malformed manifest JSON → MANIFEST_INVALID
    // -------------------------------------------------------------------------

    @Test
    void givenManifestMalformedJson_whenReadManifest_thenThrowsManifestInvalid() throws Exception {
        // given
        // manifest.json contains an incomplete JSON object — Jackson cannot deserialize it.
        Path zipPath = tempDir.resolve("manifest-malformed.zip");
        writeProgrammaticZip(zipPath,
                new ZipFixture("manifest.json", "{".getBytes(StandardCharsets.UTF_8), null)
        );

        // when / then
        assertThatThrownBy(() -> archiveService.readManifest(zipPath))
                .as("manifest.json with malformed JSON must throw MANIFEST_INVALID — D-14")
                .isInstanceOf(BackupArchiveException.class)
                .extracting("reason")
                .isEqualTo(Reason.MANIFEST_INVALID);
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /** Produces a Phase-73 export ZIP in {@code tempDir} and returns its path. */
    private Path writePhase73Export() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        archiveService.writeZip(out, Instant.now());
        Path zipPath = tempDir.resolve("export.zip");
        Files.write(zipPath, out.toByteArray());
        return zipPath;
    }

    /**
     * Builds a hand-rolled ZIP from the supplied {@link ZipFixture} entries, in order.
     *
     * @param target  destination file path
     * @param entries entries to write; order is preserved in the ZIP central directory
     * @throws IOException if writing fails
     */
    private void writeProgrammaticZip(Path target, ZipFixture... entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            for (ZipFixture fixture : entries) {
                ZipEntry entry = new ZipEntry(fixture.name());
                if (fixture.levelOverride() != null) {
                    zos.setLevel(fixture.levelOverride());
                }
                zos.putNextEntry(entry);
                zos.write(fixture.body());
                zos.closeEntry();
            }
            zos.finish();
        }
    }

    /**
     * Returns the bytes of a syntactically valid, minimal {@code manifest.json} that
     * satisfies Jackson's {@code FAIL_ON_UNKNOWN_PROPERTIES=true} deserialization into
     * {@link BackupManifest}. Used as a "harmless first entry" in programmatic ZIPs for
     * tests that exercise later-entry rejection paths (ZIP-Slip, bomb).
     */
    private byte[] minimalManifestJson() {
        String json = """
                {
                  "schema_version": 1,
                  "app_version": "test",
                  "export_date": "2026-01-01T00:00:00Z",
                  "table_counts": {}
                }
                """;
        return json.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Fixture descriptor for {@link #writeProgrammaticZip(Path, ZipFixture...)}.
     *
     * @param name          ZIP entry name (may include path separators)
     * @param body          raw bytes to write as the entry body
     * @param levelOverride deflate level override; {@code null} uses the ZipOutputStream default
     */
    private record ZipFixture(String name, byte[] body, Integer levelOverride) {}
}
