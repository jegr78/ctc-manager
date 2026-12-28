package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.ctc.TestHelper;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.RecordedIncidentService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_recorded_incident_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class RecordedIncidentBackupRoundTripIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = SitegenTestDir.create("recorded-incident-backup");
    private static final String FILE = "data/recorded-incidents.json";

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry properties) {
        properties.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        properties.add("app.backup.staging-dir", () -> ROOT.resolve("staging").toString());
        properties.add("app.backup.import-backups-dir", () -> ROOT.resolve("imports").toString());
        properties.add("ctc.site.output-dir", () -> ROOT.resolve("site").toString());
    }

    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired RecordedIncidentService service;
    @Autowired RecordedIncidentRepository incidents;
    @Autowired BackupArchiveService archives;
    @Autowired BackupImportService imports;
    @Autowired JdbcTemplate jdbc;
    private TestHelper.SeasonFixture fixture;

    @BeforeEach
    void storeIncidents() throws Exception {
        Files.createDirectories(ROOT.resolve("uploads"));
        fixture = helper.createFullSeasonFixture("TRB" + UUID.randomUUID().toString().substring(0, 6));
        var decided = service.create(fixture.race().getId(), fixture.homeTeam().getId(), RecordedIncidentValues.of("Lap 3, turn 1",
                "Test Driver · T-ALF", "Private report\n\nsecond line \uD83C\uDFC1", "- fact one\n- fact two", "Private verdict\nNote to drivers",
                LocalDate.of(2025, 3, 30), "https://example.test/clip\nhttp://example.test/other", "https://example.test/source"));
        service.create(fixture.race().getId(), null, RecordedIncidentValues.of(null, null, "Private open report", null, null, null, null, null));
        tx.executeWithoutResult(status -> incidents.findById(decided.getId()).orElseThrow().setExternalReference("https://example.test/source"));
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            seasons.findById(fixture.season().getId()).ifPresent(helper::deleteSeasonCascade);
            seasons.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
        });
    }

    @Test
    void givenDecidedAndOpenIncident_whenRestoring_thenEveryColumnSurvives() throws Exception {
        // given
        var before = stored();
        byte[] archive = export();
        tx.executeWithoutResult(status -> incidents.deleteAll());

        // when
        restore(archive);

        // then
        assertThat(stored()).hasSize(2).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(ints = {38, 39})
    void givenArchiveFromBeforeRecordedIncidents_whenRestoring_thenThereAreNone(int version) throws Exception {
        // given
        var files = entries(export());
        assertThat(files.remove(FILE)).as("the new table").isNotNull();
        files.put("manifest.json", manifest(files, version, true));

        // when
        restore(archive(files));

        // then
        assertThat(incidents.count()).isZero();
        assertThat(seasons.existsById(fixture.season().getId())).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {38, 39})
    void givenOlderArchiveWithIncidents_whenStaging_thenRejectedAndNothingChanges(int version) throws Exception {
        // given
        var files = entries(export());
        files.put("manifest.json", manifest(files, version, false));

        // when / then
        assertRejected(files, "require backup schema 40");
    }

    @Test
    void givenIncidentOfAnUnknownRace_whenStaging_thenRejectedWithoutItsText() throws Exception {
        // given
        var files = entries(export());
        var rows = (ArrayNode) JSON.readTree(files.get(FILE));
        rows.forEach(row -> ((ObjectNode) row).put("race", UUID.randomUUID().toString()));
        files.put(FILE, JSON.writeValueAsBytes(rows));

        // when / then
        assertRejected(files, "race outside the archive");
    }

    private void assertRejected(Map<String, byte[]> files, String message) {
        assertThatThrownBy(() -> restore(archive(files))).isInstanceOfSatisfying(BackupArchiveException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(BackupArchiveException.Reason.DATA_MISMATCH);
            assertThat(failure.getMessage()).contains(message).doesNotContain("Private");
        });
        assertThat(incidents.count()).as("the stored incidents stay").isEqualTo(2);
    }

    private List<String> stored() {
        return jdbc.queryForList("SELECT * FROM recorded_incidents ORDER BY case_number").stream().map(row -> {
            row.replaceAll((column, value) -> value instanceof java.sql.Clob ? text(column, row.get("id")) : value);
            return row.toString();
        }).toList();
    }

    private String text(String column, Object id) {
        return jdbc.queryForObject("SELECT " + column + " FROM recorded_incidents WHERE id = ?", String.class, id);
    }

    private static byte[] manifest(Map<String, byte[]> files, int version, boolean withoutTable) throws IOException {
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        manifest.put("schema_version", version);
        LegacyCommunityLinks.remove(files, manifest);
        if (withoutTable) ((ObjectNode) manifest.get("table_counts")).remove("recorded_incidents");
        return JSON.writeValueAsBytes(manifest);
    }

    private static Map<String, byte[]> entries(byte[] archive) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) entries.put(entry.getName(), zip.readAllBytes());
        }
        return entries;
    }

    private static byte[] archive(Map<String, byte[]> entries) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private byte[] export() throws IOException {
        var output = new ByteArrayOutputStream();
        archives.writeZip(output, Instant.now());
        return output.toByteArray();
    }

    private void restore(byte[] archive) throws IOException {
        imports.execute(imports.stage(new MockMultipartFile("file", "test-incidents.zip", "application/zip", archive)).stagingId());
    }
}
