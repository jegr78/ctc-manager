package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import db.migration.V74CommunityLinksMigrationTest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.domain.model.CommunityLinkValues;
import org.ctc.domain.repository.CommunityLinkRepository;
import org.ctc.domain.service.CommunityLinkService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.SitegenTestDir;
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

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_community_link_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class CommunityLinkBackupRoundTripIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = SitegenTestDir.create("community-link-backup");
    private static final String FILE = LegacyCommunityLinks.FILE;

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry properties) {
        properties.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        properties.add("app.backup.staging-dir", () -> ROOT.resolve("staging").toString());
        properties.add("app.backup.import-backups-dir", () -> ROOT.resolve("imports").toString());
        properties.add("ctc.site.output-dir", () -> ROOT.resolve("site").toString());
    }

    @Autowired CommunityLinkService service;
    @Autowired CommunityLinkRepository repository;
    @Autowired BackupArchiveService archives;
    @Autowired BackupImportService imports;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void storeLinks() throws IOException {
        Files.createDirectories(ROOT.resolve("uploads"));
        repository.deleteAllInBatch();
        service.save(null, "Test \uD83C\uDFC1 A", "https://example.test/" + "a".repeat(479));
        var moved = service.save(null, "Test B", "http://example.test/b?x=1#y");
        service.move(moved.getId(), CommunityLinkService.Direction.UP, 2);
    }

    @Test
    void givenOwnLinks_whenRestoring_thenEveryColumnSurvivesAndNothingIsAdded() throws Exception {
        // given
        var before = stored();
        byte[] archive = export();
        repository.deleteAllInBatch();
        service.save(null, "Test later", "https://example.test/later");

        // when
        restore(archive);

        // then
        assertThat(stored()).hasSize(2).isEqualTo(before);
    }

    @Test
    void givenArchiveWithEmptyList_whenRestoring_thenTheListIsEmpty() throws Exception {
        // given
        repository.deleteAllInBatch();
        byte[] archive = export();
        service.save(null, "Test later", "https://example.test/later");

        // when
        restore(archive);

        // then
        assertThat(repository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {40, 41})
    void givenArchiveFromBeforeCommunityLinks_whenRestoringTwice_thenExactlyTheLinksOfTheMigrationAreThere(int version) throws Exception {
        // given
        var files = entries(export());
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        manifest.put("schema_version", version);
        LegacyCommunityLinks.remove(files, manifest);
        files.put("manifest.json", JSON.writeValueAsBytes(manifest));

        // when
        restore(archive(files));
        restore(archive(files));

        // then
        assertThat(service.list()).extracting(link -> new CommunityLinkValues(link.getName(), link.getUrl())).isEqualTo(V74CommunityLinksMigrationTest.LINKS);
    }

    @Test
    void givenOlderArchiveWithLinks_whenStaging_thenRejectedAndNothingChanges() throws Exception {
        // given
        var files = entries(export());
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        files.put("manifest.json", JSON.writeValueAsBytes(manifest.put("schema_version", 41)));

        // when / then
        assertRejected(files, "require backup schema 42");
    }

    @Test
    void givenCurrentArchiveWithoutTheTable_whenStaging_thenRejectedAndNothingChanges() throws Exception {
        // given
        var files = entries(export());
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        LegacyCommunityLinks.remove(files, manifest);
        files.put("manifest.json", JSON.writeValueAsBytes(manifest));

        // when / then
        assertRejected(files, "community_links: data file missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "https://user:secret@example.test/", "HTTP://example.test/B?x=1#y"})
    void givenRefusedOrRepeatedAddress_whenStaging_thenRejectedAndNothingChanges(String url) throws Exception {
        // given
        var files = entries(export());
        var rows = (ArrayNode) JSON.readTree(files.get(FILE));
        rows.forEach(row -> {
            if (!row.get("name").asText().equals("Test B")) ((ObjectNode) row).put("url", url);
        });
        files.put(FILE, JSON.writeValueAsBytes(rows));

        // when / then
        assertRejected(files, "Community link ");
    }

    private void assertRejected(Map<String, byte[]> files, String message) {
        var before = stored();
        assertThatThrownBy(() -> restore(archive(files))).isInstanceOfSatisfying(BackupArchiveException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(BackupArchiveException.Reason.DATA_MISMATCH);
            assertThat(failure.getMessage()).contains(message).doesNotContain("example.test");
        });
        assertThat(stored()).as("the stored links stay").isEqualTo(before);
    }

    private List<String> stored() {
        return jdbc.queryForList("SELECT * FROM community_links ORDER BY sort_index").stream().map(Object::toString).toList();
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
        imports.execute(imports.stage(new MockMultipartFile("file", "test-links.zip", "application/zip", archive)).stagingId());
    }
}
