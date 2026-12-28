package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.admin.service.DataAuditService;
import org.ctc.admin.service.HomeSideSwapService;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.PlayoffSeedingService.SeedEntry;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.RaceDisqualificationService;
import org.ctc.domain.service.RacePenaltyService;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.RacePenaltyFixture;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** Swapped sides with permanent penalty and DSQ history, and the sides of playoff races, survive a backup. */
@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_home_sides_backup;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class HomeSideBackupIT extends RacePenaltyFixture {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = SitegenTestDir.create("home-side-backup");

    static {
        try {
            Files.createDirectories(ROOT.resolve("uploads"));
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry properties) {
        properties.add("app.upload-dir", () -> ROOT.resolve("uploads").toString());
        properties.add("app.backup.staging-dir", () -> ROOT.resolve("staging").toString());
        properties.add("app.backup.import-backups-dir", () -> ROOT.resolve("recovery").toString());
    }

    @Autowired private BackupArchiveService archives;
    @Autowired private BackupImportService backupImports;
    @Autowired private HomeSideSwapService swaps;
    @Autowired private RaceDisqualificationService disqualifications;
    @Autowired private DataAuditService audit;
    @Autowired private PlayoffService playoffs;
    @Autowired private PlayoffSeedingService seeding;
    @Autowired private PlayoffMatchupRepository matchups;
    @Autowired private RaceRepository raceRows;

    @Test
    void givenPenaltiesAndADsq_whenSwappedAndRestored_thenAllOfThemStayWithTheirTeams() throws Exception {
        // given
        penalty(homeId, awayId, 40, 10);
        disqualify();
        assertScores(0, 80);

        // when
        swaps.swapMatch(matchId, homeOf(raceId));

        // then
        assertScores(80, 0);
        assertPenalties();
        assertThat(auditFindings()).isEmpty();

        // when
        restore(archive());

        // then
        assertScores(80, 0);
        assertPenalties();
        assertThat(homeOf(raceId)).isEqualTo(awayId);

        // when
        penalty(awayId, homeId, 25, 0);

        // then
        assertScores(55, 0);
        assertThat(penalties.view(raceId).historyRows()).extracting(row -> row.homePenalty() + ":" + row.awayPenalty())
                .as("the old correction in the new order, then the new one").containsExactly("10:40", "25:0");

        // when
        swaps.swapMatch(matchId, homeOf(raceId));

        // then
        assertScores(0, 55);
        assertThat(auditFindings()).isEmpty();
    }

    @Test
    void givenATieDecidedByTheWinnerOfRaceOne_whenSwappedAndRecalculated_thenPointsPenaltyAndWinnerStayWithTheirTeams() throws Exception {
        // given
        tx.executeWithoutResult(status -> matches.findById(matchId).orElseThrow().getMatchday().getPhase().setTieBreakRaceWinner(true));
        penalty(homeId, awayId, 10, 0);
        assertScores(70, 70);
        assertTieBreakWinner(homeId);

        // when
        swaps.swapMatch(matchId, homeOf(raceId));
        races.saveResults(raceId, results(false));

        // then
        assertScores(70, 70);
        assertTieBreakWinner(homeId);
        assertThat(penalties.view(raceId).totals().away().penalty()).isEqualTo(10);

        // when
        races.saveResults(raceId, results(true));

        // then
        assertScores(80, 60);
        assertTieBreakWinner(null);
        assertThat(auditFindings()).isEmpty();
    }

    @Test
    void givenOnlyRaceTwoWithTheFirstTeamAtHome_whenRestored_thenOnlyAnArchiveBeforeSchema38TurnsIt() throws Exception {
        // given
        UUID matchupId = twoRacePlayoff();
        seeding.saveSeed(tx.execute(status -> matchups.findById(matchupId).orElseThrow().getRound().getPlayoff().getId()), List.of(
                new SeedEntry(matchupId, 1, homeId, 2), new SeedEntry(matchupId, 2, awayId, 1)));
        UUID first = playoffs.addRaceToMatchup(matchupId, null, null, null).getId();
        UUID second = playoffs.addRaceToMatchup(matchupId, null, null, null).getId();
        assertThat(homeOf(first)).as("the better seed starts at home").isEqualTo(awayId);
        races.deleteRace(first);
        var bytes = archive();

        // when
        restore(bytes);

        // then
        assertThat(homeOf(second)).isEqualTo(homeId);

        // when
        restore(olderArchive(bytes, 38));

        // then
        assertThat(homeOf(second)).as("schema 38 comes from an aligned database").isEqualTo(homeId);

        // when
        restore(olderArchive(bytes, 37));

        // then
        assertThat(homeOf(second)).as("an older archive is aligned by the race number").isEqualTo(awayId);
    }

    @Test
    void givenSidesSetByHand_whenRestored_thenTheDecisionAndTheRacesStay() throws Exception {
        // given
        UUID matchupId = twoRacePlayoff();
        seeding.seedTeam(matchupId, homeId, 1);
        seeding.seedTeam(matchupId, awayId, 2);
        UUID race = playoffs.addRaceToMatchup(matchupId, null, null, null).getId();
        swaps.swapMatchup(matchupId, homeOf(race));
        var bytes = archive();

        // when
        swaps.swapMatchup(matchupId, homeOf(race));
        restore(bytes);

        // then
        assertThat(homeOf(race)).isEqualTo(awayId);
        assertThat(byHand(matchupId)).isTrue();

        // when
        swaps.swapMatchup(matchupId, homeOf(race));
        restore(olderArchive(bytes, 39));

        // then
        assertThat(homeOf(race)).as("schema 39 already carries the decision").isEqualTo(awayId);
        assertThat(byHand(matchupId)).isTrue();

        // when
        restore(olderArchive(bytes, 38));

        // then
        assertThat(homeOf(race)).as("the sides of schema 38 are final").isEqualTo(awayId);
        assertThat(byHand(matchupId)).as("schema 38 knows no decision by hand").isNull();
    }

    private Boolean byHand(UUID matchupId) {
        return tx.execute(status -> matchups.findById(matchupId).orElseThrow().getManualTeam2Home());
    }

    private void assertTieBreakWinner(UUID team) {
        UUID stored = tx.execute(status -> {
            var winner = matches.findById(matchId).orElseThrow().getTieBreakWinner();
            return winner == null ? null : winner.getId();
        });
        assertThat(stored).isEqualTo(team);
    }

    private void assertPenalties() {
        var view = penalties.view(raceId);
        assertThat(view.totals().home().penalty()).as("new home team").isEqualTo(10);
        assertThat(view.totals().away().penalty()).as("new away team").isEqualTo(40);
        assertThat(view.history().getFirst().getHomeTeam().getId()).as("the recorded side is evidence and stays").isEqualTo(homeId);
        assertThat(disqualifications.view(raceId, resultOfHomeDriver()).disqualified()).isTrue();
    }

    private void penalty(UUID currentHome, UUID currentAway, int home, int away) {
        var view = penalties.view(raceId);
        penalties.save(raceId, new RacePenaltyService.Correction(currentHome, currentAway, home, away, view.revision(),
                view.fingerprint(), view.generation(), "Test ruling"), "trusted-manager");
    }

    private void disqualify() {
        var result = resultOfHomeDriver();
        var view = disqualifications.view(raceId, result);
        disqualifications.save(raceId, result, new RaceDisqualificationService.Correction(true, view.revision(), view.fingerprint(),
                view.generation(), "Test ruling"), "trusted-manager");
    }

    private UUID resultOfHomeDriver() {
        return tx.execute(status -> raceRows.findById(raceId).orElseThrow().getResults().stream()
                .filter(result -> result.getDriver().getId().equals(homeDriver)).findFirst().orElseThrow().getId());
    }

    private UUID twoRacePlayoff() {
        var playoff = playoffs.createPlayoff(seasonId, "Test home side final", 2);
        PlayoffMatchup matchup = matchups.findByRoundPlayoffId(playoff.getId()).getFirst();
        playoffs.setRoundLegs(matchup.getRound().getId(), 2);
        return matchup.getId();
    }

    private UUID homeOf(UUID race) {
        return tx.execute(status -> raceRows.findById(race).map(Race::getHomeTeam).orElseThrow().getId());
    }

    private List<DataAuditFinding> auditFindings() {
        return audit.audit().sections().stream().filter(section -> List.of(DataAuditFinding.Category.PAIRING,
                        DataAuditFinding.Category.TEAM_PENALTIES, DataAuditFinding.Category.DRIVER_DISQUALIFICATIONS,
                        DataAuditFinding.Category.STALE_AGGREGATE).contains(section.category()))
                .flatMap(section -> section.findings().stream()).filter(finding -> ownSubjects().stream().anyMatch(finding.subject()::contains)).toList();
    }

    private List<String> ownSubjects() {
        return tx.execute(status -> {
            var season = seasons.findById(seasonId).orElseThrow();
            return java.util.stream.Stream.concat(java.util.stream.Stream.of(season.getName()),
                    raceRows.findByMatchdaySeasonId(seasonId).stream().map(race -> race.getId().toString())).toList();
        });
    }

    private byte[] archive() throws Exception {
        var output = new ByteArrayOutputStream();
        archives.writeZip(output, Instant.now());
        return output.toByteArray();
    }

    private void restore(byte[] bytes) throws Exception {
        backupImports.execute(backupImports.stage(new MockMultipartFile("file", "sides.zip", "application/zip", bytes)).stagingId());
    }

    static byte[] olderArchive(byte[] current, int version) throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(current))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) files.put(entry.getName(), zip.readAllBytes());
        }
        var manifest = (ObjectNode) JSON.readTree(files.get("manifest.json"));
        LegacyCommunityLinks.remove(files, manifest);
        files.put("manifest.json", JSON.writeValueAsBytes(manifest.put("schema_version", version)));
        var rows = (ArrayNode) JSON.readTree(files.get("data/playoff-matchups.json"));
        if (version < 39) rows.forEach(row -> ((ObjectNode) row).remove("manualTeam2Home"));
        files.put("data/playoff-matchups.json", JSON.writeValueAsBytes(rows));
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
