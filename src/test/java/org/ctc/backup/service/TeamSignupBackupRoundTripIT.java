package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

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
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.SeasonTeamPerson;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamRole;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.model.TeamSignupPerson;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamPersonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_team_signup_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class TeamSignupBackupRoundTripIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = SitegenTestDir.create("team-signup-backup");
    private static final String CHANNEL = "323456789012345678";
    private static final byte[] LOGO = {1, 2, 3, 4};
    private static final Instant SUBMITTED = Instant.parse("2035-01-10T18:30:15.123456Z");
    private static final Instant DECIDED = Instant.parse("2035-07-11T19:00:00Z");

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
    @Autowired TeamSignupRepository signups;
    @Autowired SeasonTeamRepository seasonTeams;
    @Autowired SeasonTeamPersonRepository seasonTeamPeople;
    @Autowired FileStorageService files;
    @Autowired DiscordGlobalConfigRepository discordConfigs;
    @Autowired BackupArchiveService archives;
    @Autowired BackupImportService imports;
    private TestHelper.SeasonFixture fixture;
    private UUID signupId;
    private UUID seasonTeamId;
    private String logoUrl;

    @BeforeEach
    void storeApprovedSignup() throws Exception {
        Files.createDirectories(ROOT.resolve("uploads"));
        fixture = helper.createFullSeasonFixture("TSB" + UUID.randomUUID().toString().substring(0, 6));
        signupId = tx.execute(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            season.addTeam(teams.findById(fixture.homeTeam().getId()).orElseThrow());
            season.setSignupOpen(true);
            season.setSignupClosesAt(Instant.parse("2035-02-25T19:30:00Z"));
            seasons.saveAndFlush(season);
            var seasonTeam = season.findSeasonTeam(fixture.homeTeam()).orElseThrow();
            seasonTeamId = seasonTeam.getId();
            addPerson(seasonTeam, 1, TeamRole.MANAGER, "Test Second", null);
            addPerson(seasonTeam, 0, TeamRole.BROADCASTER, "Test First", "223456789012345678");
            var signup = new TeamSignup();
            signup.setSeason(season);
            signup.setSeasonTeam(seasonTeam);
            signup.setStatus(SignupStatus.APPROVED);
            signup.setName("Test Team");
            signup.setShortName("TST");
            signup.setPrimaryColor("#111111");
            signup.setSecondaryColor("#222222");
            signup.setAccentColor("#333333");
            signup.setSubmittedAt(SUBMITTED);
            signup.setDecidedAt(DECIDED);
            signup.setInternalReason("Test reason");
            signup.addPerson(TeamRole.STEWARD, "Test Steward", "test.steward");
            signup.addPerson(TeamRole.BROADCASTER, "Test Caster", null);
            signup.getPeople().getFirst().setDiscordUserId("123456789012345678");
            return signups.saveAndFlush(signup).getId();
        });
        logoUrl = files.storeBytes("signups", signupId, "logo.png", LOGO);
        tx.executeWithoutResult(status -> signups.findById(signupId).orElseThrow().setLogoUrl(logoUrl));
        signupChannel(CHANNEL);
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(fixture.season().getId()));
            signups.flush();
            seasons.findById(fixture.season().getId()).ifPresent(helper::deleteSeasonCascade);
            seasons.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
        });
    }

    @Test
    void givenApprovedSignupWithLogo_whenRestoring_thenAllFieldsPeopleAndTheFileSurvive() throws Exception {
        // given
        byte[] archive = export();
        tx.executeWithoutResult(status -> {
            signups.deleteById(signupId);
            seasonTeams.findById(seasonTeamId).orElseThrow().getPeople().clear();
        });
        signupChannel(null);
        files.delete(logoUrl);

        // when
        restore(archive);

        // then
        assertThat(Files.readAllBytes(files.resolve(logoUrl))).isEqualTo(LOGO);
        assertThat(discordConfigs.findFirstByOrderByIdAsc().getSignupChannelId()).isEqualTo(CHANNEL);
        tx.executeWithoutResult(status -> {
            var restored = signups.findById(signupId).orElseThrow();
            assertThat(restored.getSeason().getId()).isEqualTo(fixture.season().getId());
            assertThat(restored.getSeasonTeam().getId()).isEqualTo(seasonTeamId);
            assertThat(restored).extracting(TeamSignup::getStatus, TeamSignup::getName, TeamSignup::getShortName, TeamSignup::getPrimaryColor,
                            TeamSignup::getSecondaryColor, TeamSignup::getAccentColor, TeamSignup::getLogoUrl, TeamSignup::getSubmittedAt,
                            TeamSignup::getDecidedAt, TeamSignup::getInternalReason)
                    .containsExactly(SignupStatus.APPROVED, "Test Team", "TST", "#111111", "#222222", "#333333", logoUrl, SUBMITTED, DECIDED, "Test reason");
            assertThat(restored.getPeople()).extracting(TeamSignupPerson::getRole, TeamSignupPerson::getName,
                            TeamSignupPerson::getDiscordName, TeamSignupPerson::getDiscordUserId)
                    .containsExactly(tuple(TeamRole.STEWARD, "Test Steward", "test.steward", "123456789012345678"),
                            tuple(TeamRole.BROADCASTER, "Test Caster", null, null));
            assertThat(seasonTeams.findById(seasonTeamId).orElseThrow().getPeople())
                    .extracting(SeasonTeamPerson::getRole, SeasonTeamPerson::getName, SeasonTeamPerson::getDiscordUserId)
                    .containsExactly(tuple(TeamRole.BROADCASTER, "Test First", "223456789012345678"), tuple(TeamRole.MANAGER, "Test Second", null));
        });
    }

    @Test
    void givenArchiveFromBeforeTeamSignups_whenRestoring_thenThereAreNoneAndTheSeasonIsClosed() throws Exception {
        // given
        byte[] archive = asSchema37(export());

        // when
        restore(archive);

        // then
        assertThat(signups.count()).isZero();
        assertThat(seasonTeamPeople.count()).isZero();
        assertThat(seasonTeams.existsById(seasonTeamId)).isTrue();
        var season = seasons.findById(fixture.season().getId()).orElseThrow();
        assertThat(season.isSignupOpen()).isFalse();
        assertThat(season.getSignupClosesAt()).isNull();
        assertThat(discordConfigs.findFirstByOrderByIdAsc().getSignupChannelId()).as("signups channel of an older archive").isNull();
    }

    private void signupChannel(String id) {
        tx.executeWithoutResult(status -> discordConfigs.findFirstByOrderByIdAsc().setSignupChannelId(id));
    }

    private static byte[] asSchema37(byte[] archive) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) entries.put(entry.getName(), zip.readAllBytes());
        }
        assertThat(entries.keySet().removeIf(name -> name.contains("signup") || name.contains("season-team-people"))).as("the new tables and files are left out").isTrue();
        var manifest = (ObjectNode) JSON.readTree(entries.get("manifest.json"));
        manifest.put("schema_version", 37);
        ((ObjectNode) manifest.get("table_counts")).remove(List.of("team_signups", "team_signup_people", "season_team_people"));
        entries.put("manifest.json", JSON.writeValueAsBytes(manifest));
        var seasonRows = JSON.readTree(entries.get("data/seasons.json"));
        seasonRows.forEach(row -> ((ObjectNode) row).remove(List.of("signupOpen", "signupClosesAt")));
        entries.put("data/seasons.json", JSON.writeValueAsBytes(seasonRows));
        var configRows = JSON.readTree(entries.get("data/discord-global-config.json"));
        configRows.forEach(row -> assertThat(((ObjectNode) row).remove("signupChannelId").asText()).isEqualTo(CHANNEL));
        entries.put("data/discord-global-config.json", JSON.writeValueAsBytes(configRows));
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

    private static void addPerson(SeasonTeam seasonTeam, int sortIndex, TeamRole role, String name, String discordUserId) {
        var person = new SeasonTeamPerson(seasonTeam);
        person.setSortIndex(sortIndex);
        person.setRole(role);
        person.setName(name);
        person.setDiscordUserId(discordUserId);
        seasonTeam.getPeople().add(person);
    }

    private byte[] export() throws IOException {
        var output = new ByteArrayOutputStream();
        archives.writeZip(output, Instant.now());
        return output.toByteArray();
    }

    private void restore(byte[] archive) throws IOException {
        imports.execute(imports.stage(new MockMultipartFile("file", "test-signups.zip", "application/zip", archive)).stagingId());
    }
}
