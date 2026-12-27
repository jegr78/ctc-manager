package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.ctc.admin.TestDataService;
import org.ctc.backup.audit.DataImportAuditRepository;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.repository.InfoGraphicRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.InfoGraphicDefaults;
import org.ctc.domain.service.InfoGraphicService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class BackupInfoGraphicRoundTripIT {

    private static final Path IMPORT_BACKUPS_ROOT;
    static {
        try {
            IMPORT_BACKUPS_ROOT = Files.createTempDirectory("ctc-import-backups-info-graphic-it-");
            IMPORT_BACKUPS_ROOT.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to allocate import-backups tempdir", e);
        }
    }

    @DynamicPropertySource
    static void overrideImportBackupsDir(DynamicPropertyRegistry registry) {
        registry.add("app.backup.import-backups-dir", IMPORT_BACKUPS_ROOT::toString);
    }

    @Autowired private TestDataService testDataService;
    @Autowired private BackupArchiveService backupArchiveService;
    @Autowired private BackupImportService backupImportService;
    @Autowired private InfoGraphicService infoGraphicService;
    @Autowired private InfoGraphicRepository infoGraphicRepository;
    @Autowired private DiscordPostRepository discordPostRepository;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID seasonId;

    @BeforeEach
    void seedFixture() {
        testDataService.seed();
        seasonId = transactionTemplate.execute(status -> seasonRepository.findAll().stream()
                .filter(season -> season.getName().startsWith("Test"))
                .findFirst().orElseThrow().getId());
    }

    @AfterEach
    void removeGraphics() {
        transactionTemplate.executeWithoutResult(status -> {
            for (var graphic : infoGraphicRepository.findBySeasonIdOrderBySortIndexAscIdAsc(seasonId)) {
                discordPostRepository.deleteAll(discordPostRepository.findByPostTypeAndInfoGraphicId(DiscordPostType.INFO_GRAPHIC, graphic.getId()));
                infoGraphicRepository.delete(graphic);
            }
        });
    }

    @Autowired
    private DataImportAuditRepository dataImportAudits;

    @AfterEach
    void removeImportAudits() {
        dataImportAudits.deleteAll();
    }

    @Test
    void givenInfoGraphicsAndTheirDiscordPost_whenExportedAndImported_thenTextsOrderAndPostReferenceSurvive() throws Exception {
        // given
        var graphics = infoGraphicService.createDefaults(seasonId, InfoGraphicDefaults.CTC_2027);
        var quickFacts = graphics.getFirst();
        transactionTemplate.executeWithoutResult(status -> discordPostRepository.save(post(quickFacts.getId())));

        // when
        var baos = new ByteArrayOutputStream();
        backupArchiveService.writeZip(baos, Instant.now());
        var preview = backupImportService.stage(new MockMultipartFile("file", "info-graphics.zip", "application/zip", baos.toByteArray()));
        backupImportService.execute(preview.stagingId());

        // then
        transactionTemplate.executeWithoutResult(status -> {
            var restored = infoGraphicRepository.findBySeasonIdOrderBySortIndexAscIdAsc(seasonId);
            assertThat(restored).extracting(g -> g.getSlug()).containsExactly("quick-facts", "lobby-host", "race-director");
            assertThat(restored.getFirst().getBullets()).isEqualTo(quickFacts.getBullets());
            assertThat(restored.getFirst().isShowInStream()).isTrue();
            assertThat(discordPostRepository.findByPostTypeAndInfoGraphicId(DiscordPostType.INFO_GRAPHIC, quickFacts.getId()))
                    .as("the Discord post keeps its info graphic reference").hasSize(1);
        });
    }

    private static DiscordPost post(UUID graphicId) {
        var post = new DiscordPost();
        post.setChannelId("100000000000000001");
        post.setMessageId("100000000000000002");
        post.setWebhookId("100000000000000001");
        post.setWebhookToken("token");
        post.setPostType(DiscordPostType.INFO_GRAPHIC);
        post.setInfoGraphicId(graphicId);
        post.setPostedAt(LocalDateTime.now());
        return post;
    }
}
