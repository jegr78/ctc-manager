package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.ctc.TestHelper;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.service.DriverAccountService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_driver_account_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class DriverAccountBackupRoundTripIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = SitegenTestDir.create("driver-account-backup");
    private static final String FILE = "data/drivers.json";
    private static final String ACCOUNT = "423456789012345678";

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry properties) {
        properties.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        properties.add("app.backup.staging-dir", () -> ROOT.resolve("staging").toString());
        properties.add("app.backup.import-backups-dir", () -> ROOT.resolve("imports").toString());
        properties.add("ctc.site.output-dir", () -> ROOT.resolve("site").toString());
    }

    @Autowired TestHelper helper;
    @Autowired DriverRepository drivers;
    @Autowired DriverAccountService accounts;
    @Autowired BackupArchiveService archives;
    @Autowired BackupImportService imports;
    private Driver linked;
    private Driver marked;

    @BeforeEach
    void storeDrivers() throws Exception {
        Files.createDirectories(ROOT.resolve("uploads"));
        drivers.findByDiscordUserId(ACCOUNT).ifPresent(earlier -> accounts.change(earlier.getId(), null, ACCOUNT));
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        linked = helper.createDriver("Test_Dl_" + suffix, "Test Linked");
        marked = helper.createDriver("Test_Dm_" + suffix, "Test Marked");
        accounts.change(linked.getId(), ACCOUNT, null);
        accounts.markNotOnDiscord(marked.getId(), true);
    }

    @Test
    void givenLinkedAndMarkedDriver_whenRestoring_thenBothSurvive() throws Exception {
        // given
        byte[] archive = export();
        accounts.change(linked.getId(), null, ACCOUNT);
        accounts.markNotOnDiscord(marked.getId(), false);

        // when
        restore(archive);

        // then
        assertThat(drivers.findById(linked.getId()).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT);
        assertThat(drivers.findById(marked.getId()).orElseThrow().isNotOnDiscord()).isTrue();
    }

    @Test
    void givenArchiveFromBeforeAccounts_whenRestoring_thenNobodyHasOne() throws Exception {
        // given
        var files = older(row -> row.remove(List.of("discordUserId", "notOnDiscord")));

        // when
        restore(archive(files));

        // then
        assertThat(drivers.findAll()).isNotEmpty().allSatisfy(driver -> {
            assertThat(driver.getDiscordUserId()).isNull();
            assertThat(driver.isNotOnDiscord()).isFalse();
        });
    }

    @Test
    void givenOlderArchiveWithAccount_whenStaging_thenRefusedAndNothingChanges() throws Exception {
        // given
        var files = older(row -> { });

        // when / then
        assertThatThrownBy(() -> restore(archive(files))).isInstanceOfSatisfying(BackupArchiveException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(BackupArchiveException.Reason.DATA_MISMATCH);
            assertThat(failure.getMessage()).contains("backup schema 45").doesNotContain(ACCOUNT);
        });
        assertThat(drivers.findById(linked.getId()).orElseThrow().getDiscordUserId()).isEqualTo(ACCOUNT);
    }

    private Map<String, byte[]> older(Consumer<ObjectNode> change) throws IOException {
        var files = entries(export());
        var rows = JSON.readTree(files.get(FILE));
        rows.forEach(row -> change.accept((ObjectNode) row));
        files.put(FILE, JSON.writeValueAsBytes(rows));
        files.put("manifest.json", JSON.writeValueAsBytes(((ObjectNode) JSON.readTree(files.get("manifest.json"))).put("schema_version", 44)));
        return files;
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
        imports.execute(imports.stage(new MockMultipartFile("file", "test-drivers.zip", "application/zip", archive)).stagingId());
    }
}
