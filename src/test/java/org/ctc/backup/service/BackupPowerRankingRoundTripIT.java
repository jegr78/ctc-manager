package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.ctc.admin.TestDataService;
import org.ctc.backup.audit.DataImportAuditRepository;
import org.ctc.domain.model.PowerRanking;
import org.ctc.domain.repository.PowerRankingRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.PowerRankingService;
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
class BackupPowerRankingRoundTripIT {

    private static final Path IMPORT_BACKUPS_ROOT;
    static {
        try {
            IMPORT_BACKUPS_ROOT = Files.createTempDirectory("ctc-import-backups-power-ranking-it-");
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
    @Autowired private PowerRankingService powerRankingService;
    @Autowired private PowerRankingRepository powerRankings;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    @Autowired private org.ctc.domain.service.PlayoffService playoffService;
    @Autowired private org.ctc.domain.service.SeasonPhaseService phaseService;

    private UUID seasonId;
    private UUID playoffPhaseId;

    @BeforeEach
    void seedFixture() {
        testDataService.seed();
        seasonId = transactionTemplate.execute(status -> seasonRepository.findAll().stream()
                .filter(season -> season.getName().startsWith("Test"))
                .filter(season -> phaseService.findByType(season.getId(), org.ctc.domain.model.PhaseType.PLAYOFF).isEmpty())
                .findFirst().orElseThrow().getId());
        playoffPhaseId = transactionTemplate.execute(status -> playoffService.createPlayoff(seasonId, "Test ranked playoff", 4).getPhase().getId());
    }

    @AfterEach
    void removeRankings() {
        transactionTemplate.executeWithoutResult(status -> powerRankings.deleteAll(powerRankings.findBySeasonId(seasonId)));
        phaseService.delete(playoffPhaseId);
    }

    @Autowired
    private DataImportAuditRepository dataImportAudits;

    @AfterEach
    void removeImportAudits() {
        dataImportAudits.deleteAll();
    }

    @Test
    void givenRankingsOfPreSeasonMatchdayAndSeasonEnd_whenExportedAndImported_thenStandsOrderAndSubtitleSurvive() throws Exception {
        // given
        var stand = powerRankingService.view(seasonId, seasonId).next().id();
        var order = transactionTemplate.execute(status -> powerRankingService.view(seasonId, stand).teams().reversed().stream()
                .map(ranked -> ranked.seasonTeam().getTeam().getId()).toList());
        powerRankingService.save(seasonId, seasonId, "", order, Map.of());
        powerRankingService.save(seasonId, stand, "Opening night", order, Map.of(order.getFirst(), 42));
        var last = powerRankingService.view(seasonId, seasonId).phases().getLast().stands().getFirst().id();
        powerRankingService.save(seasonId, last, "The end", order, Map.of(order.getFirst(), 43));
        assertThat(powerRankings.findBySeasonId(seasonId)).filteredOn(ranking -> ranking.getPlayoffRound() != null).as("kept with the final").hasSize(1);

        // when
        var baos = new ByteArrayOutputStream();
        backupArchiveService.writeZip(baos, Instant.now());
        var preview = backupImportService.stage(new MockMultipartFile("file", "power-rankings.zip", "application/zip", baos.toByteArray()));
        backupImportService.execute(preview.stagingId());

        // then
        transactionTemplate.executeWithoutResult(status -> {
            assertThat(powerRankings.findBySeasonId(seasonId)).extracting(PowerRanking::standId).containsExactlyInAnyOrder(seasonId, stand, last);
            assertThat(powerRankingService.view(seasonId, last).teams().getFirst().rating()).isEqualTo(43);
            var restored = powerRankingService.view(seasonId, stand);
            assertThat(restored.saved()).isTrue();
            assertThat(restored.subtitle()).isEqualTo("Opening night");
            assertThat(restored.teams().getFirst().rating()).isEqualTo(42);
            assertThat(restored.teams()).extracting(ranked -> ranked.seasonTeam().getTeam().getId()).containsExactlyElementsOf(order);
        });
    }
}
