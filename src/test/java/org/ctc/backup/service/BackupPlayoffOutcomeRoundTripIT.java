package org.ctc.backup.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.TestDataService;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffRoundRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffService;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Sort;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exports a playoff matchup decided as a bye or a walkover and checks that the outcome survives
 * the backup import.
 */
@SpringBootTest
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_playoff_outcome_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@ActiveProfiles("dev")
@Tag("integration")
class BackupPlayoffOutcomeRoundTripIT {

    private static final Path IMPORT_BACKUPS_ROOT;
    static {
        try {
            IMPORT_BACKUPS_ROOT = Files.createTempDirectory("ctc-import-backups-playoff-outcome-it-");
            IMPORT_BACKUPS_ROOT.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to allocate import-backups tempdir", e);
        }
    }

    private static final Path UPLOADS = SitegenTestDir.create("playoff-outcome-uploads");

    @DynamicPropertySource
    static void overrideImportBackupsDir(DynamicPropertyRegistry registry) {
        registry.add("app.backup.import-backups-dir", IMPORT_BACKUPS_ROOT::toString);
        registry.add("app.upload-dir", UPLOADS::toString);
    }

    @Autowired private TestDataService testDataService;
    @Autowired private BackupArchiveService backupArchiveService;
    @Autowired private BackupImportService backupImportService;
    @Autowired private PlayoffMatchupRepository playoffMatchupRepository;
    @Autowired private MatchdayRepository matchdayRepository;
    @Autowired private RaceRepository raceRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private PlayoffRoundRepository playoffRoundRepository;
    @Autowired private TeamRepository teamRepository;
    @Autowired private PlayoffService playoffService;
    @Autowired private TestHelper testHelper;

    @BeforeEach
    void seedFixture() {
        testDataService.seed();
    }

    @AfterEach
    void cleanImportBackupsRoot() throws IOException {
        if (Files.exists(IMPORT_BACKUPS_ROOT)) {
            try (var stream = Files.walk(IMPORT_BACKUPS_ROOT)) {
                stream.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                        .filter(p -> !p.equals(IMPORT_BACKUPS_ROOT))
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                            }
                        });
            }
        }
    }

    @Test
    void givenMatchupDecidedAsABye_whenExportedAndImported_thenTheByeSurvives() throws Exception {
        // given
        UUID matchupId = mutateFirstMatchupWithTeams(matchup -> matchup.setBye(true));

        // when
        runFullBackupRoundTrip();

        // then
        assertThat(playoffMatchupRepository.findById(matchupId).orElseThrow().isBye()).as("bye after restore").isTrue();
    }

    @Test
    void givenMatchupDecidedByWalkover_whenExportedAndImported_thenTheForfeitingTeamSurvives() throws Exception {
        // given
        UUID[] forfeiter = new UUID[1];
        UUID matchupId = mutateFirstMatchupWithTeams(matchup -> {
            matchup.setWalkoverTeam(matchup.getTeam2());
            forfeiter[0] = matchup.getTeam2().getId();
        });

        // when
        runFullBackupRoundTrip();

        // then
        var restored = transactionTemplate.execute(status -> {
            var walkoverTeam = playoffMatchupRepository.findById(matchupId).orElseThrow().getWalkoverTeam();
            return walkoverTeam == null ? null : walkoverTeam.getId();
        });
        assertThat(restored).as("forfeiting team after restore").isEqualTo(forfeiter[0]);
    }

    @Test
    void givenKnockoutMatchesWithABroadcast_whenRestored_thenOnlyAnArchiveBeforeSchema41LosesIt() throws Exception {
        // given
        UUID matchupId = mutateFirstMatchupWithTeams(matchup -> {
            matchup.setStreamLink("text from before the check");
            matchup.setStreamer("Test streamer");
        });
        var season = testHelper.createSeason("Test Broadcast " + UUID.randomUUID());
        try {
            UUID placementId = transactionTemplate.execute(status -> {
                var match = playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Test Placement", 2, 9,
                        PlacementMatches.NONE, 1, null, null, null, null, null, null, false)).getRounds().getFirst().getMatchups().getFirst();
                match.setStreamLink("https://example.test/placement");
                return match.getId();
            });
            var archive = export();

            // when
            restore(archive);

            // then
            assertThat(playoffMatchupRepository.findById(matchupId).orElseThrow()).satisfies(matchup -> {
                assertThat(matchup.getStreamLink()).isEqualTo("text from before the check");
                assertThat(matchup.getStreamer()).isEqualTo("Test streamer");
            });
            assertThat(playoffMatchupRepository.findById(placementId).orElseThrow().getStreamLink()).isEqualTo("https://example.test/placement");

            // when
            restore(HomeSideBackupIT.olderArchive(archive, 40));

            // then
            assertThat(playoffMatchupRepository.findById(matchupId).orElseThrow().getStreamLink()).as("schema 40 knows no playoff broadcast").isNull();
        } finally {
            transactionTemplate.executeWithoutResult(status -> testHelper.deleteSeasonCascade(season));
        }
    }

    @Test
    void givenArchiveWithTwoLegsSharingALabel_whenImported_thenTheirLabelsAreDistinct() throws Exception {
        // given
        var matchups = new ArrayList<UUID>();
        var races = new ArrayList<Race>();
        transactionTemplate.executeWithoutResult(status -> {
            var round = playoffMatchupRepository.findAll().getFirst().getRound();
            for (int position : new int[] {7, 8}) {
                var matchup = new PlayoffMatchup();
                matchup.setRound(round);
                matchup.setBracketPosition(position);
                matchups.add(playoffMatchupRepository.save(matchup).getId());
                races.add(legWithSharedLabel(matchup));
            }
        });
        var days = races.stream().map(race -> race.getMatchday().getId()).toList();

        // when
        List<String> labels;
        try {
            runFullBackupRoundTrip();
            labels = days.stream().map(id -> matchdayRepository.findById(id).orElseThrow().getLabel()).toList();
        } finally {
            transactionTemplate.executeWithoutResult(status -> {
                raceRepository.deleteAllById(races.stream().map(Race::getId).toList());
                raceRepository.flush();
                matchdayRepository.deleteAllById(days);
                playoffMatchupRepository.deleteAllById(matchups);
            });
        }

        // then
        assertThat(labels).as("labels after restore").satisfiesExactly(
                first -> assertThat(first).endsWith(" 8 - Race 9"), second -> assertThat(second).endsWith(" 9 - Race 9"));
    }

    @Test
    void givenArchiveBeforeSchema38WithOneTeamAtHomeInBothRaces_whenImported_thenTheSecondTeamHasRaceTwo() throws Exception {
        // given
        var races = new ArrayList<Race>();
        var added = new UUID[1];
        transactionTemplate.executeWithoutResult(status -> {
            var ready = playoffMatchupRepository.findAll(Sort.by(Sort.Order.asc("id"))).stream().filter(PlayoffMatchup::isReady).findFirst().orElseThrow();
            var matchup = new PlayoffMatchup(ready.getRound(), 7);
            matchup.setTeam1(ready.getTeam1());
            matchup.setTeam2(ready.getTeam2());
            added[0] = playoffMatchupRepository.save(matchup).getId();
            for (int number : new int[] {1, 2}) {
                var race = new Race();
                race.setMatchday(matchdayRepository.save(new Matchday(ready.getRound().getPlayoff().getPhase(), "Test home race " + number, 300 + number)));
                race.setPlayoffMatchup(matchup);
                races.add(raceRepository.save(race));
            }
        });

        // when / then
        try {
            restore(HomeSideBackupIT.olderArchive(export(), 37));
            transactionTemplate.executeWithoutResult(status -> {
                var matchup = playoffMatchupRepository.findById(added[0]).orElseThrow();
                var homes = races.stream().map(race -> raceRepository.findById(race.getId()).orElseThrow().getHomeTeam().getId()).toList();
                assertThat(homes).as("home team of race 1 and race 2").containsExactly(matchup.getTeam1().getId(), matchup.getTeam2().getId());
            });
        } finally {
            transactionTemplate.executeWithoutResult(status -> {
                raceRepository.deleteAllById(races.stream().map(Race::getId).toList());
                raceRepository.flush();
                matchdayRepository.deleteAllById(races.stream().map(race -> race.getMatchday().getId()).toList());
                playoffMatchupRepository.deleteById(added[0]);
            });
        }
    }

    @Test
    void givenArchiveWithFormerPlacementNames_whenImported_thenRoundAndMatchdayAreRenamed() throws Exception {
        // given
        var season = testHelper.createSeason("Test Former Names " + UUID.randomUUID());
        try {
            var ids = transactionTemplate.execute(status -> {
                var bracket = playoffService.createBracket(season.getId(), new PlayoffService.BracketSetup(PhaseType.PLACEMENT, "Test Placement", 8, 9,
                        PlacementMatches.ALL, 1, null, null, null, null, null, null, false));
                var opening = bracket.getRounds().getFirst();
                for (int i = 0; i < 5; i++) {
                    var team = testHelper.createTeam("Test Former Name " + i, "T-FN" + i);
                    opening.getMatchups().get(i % 4).setSlot(i < 4, team);
                }
                var race = playoffService.addRaceToMatchup(opening.getMatchups().getFirst().getId(), null, null, null);
                for (int position = 1; position < 4; position++) playoffService.declareBye(opening.getMatchups().get(position).getId());
                opening.setLabel("Places 9-16");
                race.getMatchday().setLabel("Places 9-16 1");
                return new UUID[] {opening.getId(), race.getMatchday().getId()};
            });

            // when
            runFullBackupRoundTrip();

            // then
            assertThat(playoffRoundRepository.findById(ids[0]).orElseThrow().getLabel()).isEqualTo("Places 9-13");
            assertThat(matchdayRepository.findById(ids[1]).orElseThrow().getLabel()).as("the only match has no number").isEqualTo("Places 9-13");
        } finally {
            transactionTemplate.executeWithoutResult(status -> {
                testHelper.deleteSeasonCascade(season);
                teamRepository.deleteAll(teamRepository.findAll().stream().filter(team -> team.getShortName().startsWith("T-FN")).toList());
            });
        }
    }

    private Race legWithSharedLabel(PlayoffMatchup matchup) {
        var round = matchup.getRound();
        var day = matchdayRepository.save(new Matchday(round.getPlayoff().getPhase(), round.getLabel() + " - Leg 9", 109));
        var race = new Race();
        race.setMatchday(day);
        race.setPlayoffMatchup(matchup);
        return raceRepository.save(race);
    }

    private UUID mutateFirstMatchupWithTeams(java.util.function.Consumer<PlayoffMatchup> mutator) {
        return transactionTemplate.execute(status -> {
            PlayoffMatchup matchup = playoffMatchupRepository.findAll(Sort.by(Sort.Order.asc("id"))).stream()
                    .filter(PlayoffMatchup::isReady)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the seed has no playoff matchup with two teams"));
            mutator.accept(matchup);
            playoffMatchupRepository.save(matchup);
            return matchup.getId();
        });
    }

    private void runFullBackupRoundTrip() throws Exception {
        restore(export());
    }

    private byte[] export() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        backupArchiveService.writeZip(baos, Instant.now());
        return baos.toByteArray();
    }

    private void restore(byte[] archive) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "playoff-outcome-roundtrip-export.zip", "application/zip", archive);
        backupImportService.execute(backupImportService.stage(file).stagingId());
    }
}
