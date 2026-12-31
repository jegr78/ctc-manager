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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.ctc.TestHelper;
import org.ctc.backup.exception.BackupArchiveException;
import org.ctc.discord.service.DiscordGlobalConfigService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_roster_request_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class RosterRequestBackupRoundTripIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = SitegenTestDir.create("roster-request-backup");
    private static final String FILE = "data/roster-requests.json";
    private static final String CONFIG_FILE = "data/discord-global-config.json";
    private static final String ROLE = "323456789012345678";

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry properties) {
        properties.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        properties.add("app.backup.staging-dir", () -> ROOT.resolve("staging").toString());
        properties.add("app.backup.import-backups-dir", () -> ROOT.resolve("imports").toString());
        properties.add("ctc.site.output-dir", () -> ROOT.resolve("site").toString());
    }

    @Autowired TestHelper helper;
    @Autowired RosterRequestRepository requests;
    @Autowired DiscordGlobalConfigService discordConfigs;
    @Autowired BackupArchiveService archives;
    @Autowired BackupImportService imports;
    @Autowired JdbcTemplate jdbc;
    private final UUID batch = UUID.randomUUID();
    private TestHelper.SeasonFixture fixture;

    @BeforeEach
    void storeRequestsAndRole() throws Exception {
        Files.createDirectories(ROOT.resolve("uploads"));
        requests.deleteAll();
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        fixture = helper.createFullSeasonFixture("TRR" + suffix);
        var rejected = request(RosterRequestKind.RENAME, helper.createDriver("Test_Rr_" + suffix, "Test Roster Driver"), 0);
        rejected.setStatus(RosterRequestStatus.REJECTED);
        rejected.setDecidedBy("Private admin");
        rejected.setDecidedAt(Instant.parse("2027-07-11T19:00:00.654321Z"));
        rejected.setReason("Private reason");
        requests.saveAndFlush(rejected);
        requests.saveAndFlush(request(RosterRequestKind.ADD, null, 1));
        role(ROLE);
    }

    @Test
    void givenDecidedAndOpenRequest_whenRestoring_thenEveryColumnAndTheRoleSurvive() throws Exception {
        // given
        var before = stored();
        byte[] archive = export();
        requests.deleteAll();
        role(null);

        // when
        restore(archive);

        // then
        assertThat(stored()).hasSize(2).isEqualTo(before);
        assertThat(discordConfigs.current().getTeamManagerRoleId()).isEqualTo(ROLE);
    }

    @Test
    void givenArchiveFromBeforeRosterRequests_whenRestoring_thenThereAreNoneAndNoRole() throws Exception {
        // given
        var files = entries(export());
        assertThat(files.remove(FILE)).as("the new table").isNotNull();
        var configs = JSON.readTree(files.get(CONFIG_FILE));
        configs.forEach(row -> ((ObjectNode) row).remove("teamManagerRoleId"));
        files.put(CONFIG_FILE, JSON.writeValueAsBytes(configs));
        var manifest = manifest(files);
        ((ObjectNode) manifest.get("table_counts")).remove("roster_requests");
        files.put("manifest.json", JSON.writeValueAsBytes(manifest));

        // when
        restore(archive(files));

        // then
        assertThat(requests.count()).isZero();
        assertThat(discordConfigs.current().getTeamManagerRoleId()).isNull();
    }

    @Test
    void givenOlderArchiveWithRequests_whenStaging_thenRefusedAndNothingChanges() throws Exception {
        // given
        role(null);
        var files = entries(export());
        files.put("manifest.json", JSON.writeValueAsBytes(manifest(files)));

        // when / then
        assertThatThrownBy(() -> restore(archive(files))).isInstanceOfSatisfying(BackupArchiveException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(BackupArchiveException.Reason.DATA_MISMATCH);
            assertThat(failure.getMessage()).contains("backup schema 44").doesNotContain("Private");
        });
        assertThat(requests.count()).as("the stored requests stay").isEqualTo(2);
    }

    private RosterRequest request(RosterRequestKind kind, Driver driver, int position) {
        var request = new RosterRequest();
        request.setSeason(fixture.season());
        request.setTeam(fixture.homeTeam());
        request.setKind(kind);
        request.setDriver(driver);
        request.setPsnId("Private_" + position);
        request.setDisplayName("Private name");
        request.setBatchId(batch);
        request.setPosition(position);
        request.setChannelId("223456789012345678");
        request.setSubmittedBy("123456789012345678");
        request.setSubmittedAt(Instant.parse("2027-03-28T01:30:15.123456Z"));
        return request;
    }

    private void role(String id) {
        jdbc.update("update discord_global_config set team_manager_role_id = ?", id);
    }

    private List<Map<String, Object>> stored() {
        return jdbc.queryForList("select * from roster_requests order by position");
    }

    private static ObjectNode manifest(Map<String, byte[]> files) throws IOException {
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        return manifest.put("schema_version", 43);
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
        imports.execute(imports.stage(new MockMultipartFile("file", "test-roster.zip", "application/zip", archive)).stagingId());
    }
}
