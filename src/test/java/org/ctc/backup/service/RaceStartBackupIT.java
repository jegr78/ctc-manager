package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.RacePenaltyFixture;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_race_start_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class RaceStartBackupIT extends RacePenaltyFixture {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Path ROOT = SitegenTestDir.create("race-start-backup");
    static final String RACES = "data/races.json";
    static final Instant START = Instant.parse("2026-07-01T19:30:00Z");
    static {
        try { Files.createDirectories(ROOT.resolve("uploads")); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry properties) {
        properties.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        properties.add("app.backup.staging-dir", () -> ROOT.resolve("staging").toString());
        properties.add("app.backup.import-backups-dir", () -> ROOT.resolve("recovery").toString());
    }
    @Autowired BackupArchiveService archives;
    @MockitoSpyBean BackupImportService backupImports;
    @Autowired RaceRepository raceRows;
    @Autowired JdbcTemplate jdbc;

    @Test
    void givenRaceStart_whenExportingAndRestoring_thenWriteAndKeepTheUtcInstant() throws Exception {
        // given
        setStart(START);
        var files = unzip(archive());
        // when
        restore(files);
        // then
        assertThat(raceRow(files).get("dateTime").asText()).isEqualTo("2026-07-01T19:30:00Z");
        assertThat(start()).isEqualTo(START);
    }

    @Test
    void givenTimesInTheHourBerlinSkips_whenExportingAndRestoring_thenEveryColumnKeepsThem() throws Exception {
        // given
        var skipped = Instant.parse("2026-03-29T02:30:00Z");
        var created = LocalDateTime.parse("2026-03-29T02:30:00");
        var original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
        try {
            setStart(skipped);
            tx.executeWithoutResult(status -> jdbc.update("UPDATE races SET created_at = ? WHERE id = ?", created, raceId));
            var files = unzip(archive());
            setStart(START);
            // when
            restore(files);
            // then
            assertThat(raceRow(files).get("dateTime").asText()).isEqualTo("2026-03-29T02:30:00Z");
            assertThat(start()).isEqualTo(skipped);
            assertThat(raceRows.findById(raceId).orElseThrow().getCreatedAt()).as("row time").isEqualTo(created);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void givenSchema28LondonWallTime_whenRestoring_thenStoreTheSameInstantInUtc() throws Exception {
        // given
        setStart(Instant.parse("2020-01-01T00:00:00Z"));
        var files = unzip(archive());
        downgrade(files, 28);
        raceRow(files).put("dateTime", "2026-07-01T20:30:00");
        files.put(RACES, JSON.writeValueAsBytes(races(files)));
        // when
        restore(files);
        // then
        assertThat(start()).as("20:30 London summer time is 19:30 UTC").isEqualTo(START);
    }

    @Test
    void givenSchema29StartWithoutOffset_whenStaging_thenRejectBeforeWiping() throws Exception {
        // given
        setStart(START);
        var files = unzip(archive());
        raceRow(files).put("dateTime", "2026-07-01T19:30:00");
        files.put(RACES, JSON.writeValueAsBytes(races(files)));
        // when / then
        assertThatThrownBy(() -> backupImports.stage(upload(zip(files)))).isInstanceOfSatisfying(BackupArchiveException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(BackupArchiveException.Reason.DATA_MISMATCH);
            assertThat(failure.getMessage()).contains("Invalid race start");
        });
        verify(backupImports, never()).wipeAllTables(anyMap());
        assertThat(start()).isEqualTo(START);
    }

    private void setStart(Instant start) {
        tx.executeWithoutResult(status -> raceRows.findById(raceId).orElseThrow().setDateTime(start));
    }
    private Instant start() { return tx.execute(status -> raceRows.findById(raceId).orElseThrow().getDateTime()); }
    private void restore(LinkedHashMap<String, byte[]> files) throws Exception {
        var staged = backupImports.stage(upload(zip(files)));
        backupImports.execute(staged.stagingId());
    }
    private void downgrade(LinkedHashMap<String, byte[]> files, int version) throws IOException {
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        manifest.put("schema_version", version);
        LegacyCommunityLinks.remove(files, manifest);
        files.put("manifest.json", JSON.writeValueAsBytes(manifest));
        LegacyRaceStarts.asLondonWallTime(files);
    }
    private ArrayNode cached;
    private ArrayNode races(LinkedHashMap<String, byte[]> files) throws IOException {
        if (cached == null) cached = (ArrayNode) JSON.readTree(files.get(RACES));
        return cached;
    }
    private ObjectNode raceRow(LinkedHashMap<String, byte[]> files) throws IOException {
        for (var row : races(files)) if (row.path("id").asText().equals(raceId.toString())) return (ObjectNode) row;
        throw new AssertionError("race row missing from the archive");
    }
    private byte[] archive() throws Exception { var out = new ByteArrayOutputStream(); archives.writeZip(out, Instant.now()); return out.toByteArray(); }
    private MockMultipartFile upload(byte[] bytes) { return new MockMultipartFile("file", "race-start.zip", "application/zip", bytes); }
    private LinkedHashMap<String, byte[]> unzip(byte[] original) throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(original))) {
            ZipEntry entry; while ((entry = zip.getNextEntry()) != null) files.put(entry.getName(), zip.readAllBytes());
        }
        return files;
    }
    private byte[] zip(LinkedHashMap<String, byte[]> files) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            for (var entry : files.entrySet()) { zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue()); zip.closeEntry(); }
        }
        return out.toByteArray();
    }
}
