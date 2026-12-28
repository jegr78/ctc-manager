package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.RaceAttachment;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchScoringRepository;
import org.ctc.domain.repository.RaceAttachmentRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceScoringRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;

/** Commits its data, because stored files only follow a committed deletion. */
@CtcDevSpringBootContext
@Tag("integration")
class StoredFileCleanupIT {

    private static final byte[] PNG = TestImages.png(64, 48);

    @Autowired TestHelper helper;
    @Autowired RaceService raceService;
    @Autowired MatchService matchService;
    @Autowired MatchdayService matchdayService;
    @Autowired SeasonManagementService seasonService;
    @Autowired TeamManagementService teamService;
    @Autowired CarService carService;
    @Autowired TrackService trackService;
    @Autowired RaceAttachmentService attachmentService;
    @Autowired InfoGraphicService infoGraphics;
    @Autowired FileStorageService files;
    @Autowired RaceRepository races;
    @Autowired RaceAttachmentRepository attachments;
    @Autowired SeasonRepository seasons;
    @Autowired RaceScoringRepository raceScorings;
    @Autowired MatchScoringRepository matchScorings;
    @Autowired TeamRepository teams;
    @Autowired CarRepository cars;
    @Autowired TrackRepository tracks;
    @Autowired PlatformTransactionManager transactionManager;

    private TestHelper.SeasonFixture fixture;
    private UUID raceId;
    private Path raceFolder;

    @BeforeEach
    void setUp() {
        String prefix = "T-SFC-" + UUID.randomUUID().toString().substring(0, 4);
        fixture = helper.createFullSeasonFixture(prefix);
        raceId = fixture.race().getId();
        raceFolder = files.resolve("/uploads/races/" + raceId);
    }

    @AfterEach
    void cleanUp() throws Exception {
        seasons.findById(fixture.season().getId()).ifPresent(helper::deleteSeasonCascade);
        for (var team : List.of(fixture.homeTeam(), fixture.awayTeam())) {
            if (teams.existsById(team.getId())) teams.deleteById(team.getId());
        }
        FileSystemUtils.deleteRecursively(raceFolder);
    }

    @Test
    void givenRaceWithAttachmentAndGraphic_whenDeletingTheRace_thenItsFolderIsRemovedAfterCommit() throws Exception {
        // given
        attachmentService.uploadAttachment(raceId, png("test.png"));
        Files.write(raceFolder.resolve("results.png"), PNG);

        // when
        raceService.deleteRace(raceId);

        // then
        assertThat(races.existsById(raceId)).as("race").isFalse();
        assertThat(raceFolder).as("attachments and graphics go with the race").doesNotExist();
    }

    @Test
    void givenRaceWithAttachment_whenTheDeletionRollsBack_thenItsFilesStay() {
        // given
        attachmentService.uploadAttachment(raceId, png("test.png"));

        // when
        rolledBack(() -> raceService.deleteRace(raceId));

        // then
        assertThat(files.exists(attachmentsOfRace().getFirst().getUrl())).as("the row still points to its file").isTrue();
    }

    @Test
    void givenMatchWithRaceFiles_whenDeletingTheMatch_thenTheRaceFolderIsRemoved() {
        // given
        attachmentService.uploadAttachment(raceId, png("test.png"));

        // when
        matchService.deleteMatch(fixture.match().getId());

        // then
        assertThat(races.existsById(raceId)).as("race").isFalse();
        assertThat(raceFolder).as("a race deleted by cascade").doesNotExist();
    }

    @Test
    void givenMatchdayWithRaceFilesTrailerAndBroadcastGraphics_whenDeletingIt_thenAllFoldersAreRemoved() throws Exception {
        // given
        UUID id = fixture.matchday().getId();
        attachmentService.uploadAttachment(raceId, png("test.png"));
        var trailer = folderWithFile("/uploads/trailers/matchday/" + id, "trailer.mp4");
        var broadcast = folderWithFile("/uploads/broadcast/matchdays/" + id, "schedule.png");
        var otherTrailer = folderWithFile("/uploads/trailers/matchday/" + UUID.randomUUID(), "trailer.mp4");
        try {
            // when
            rolledBack(() -> matchdayService.deleteMatchday(id));

            // then
            assertThat(List.of(raceFolder, trailer, broadcast)).as("a rollback keeps every file").allMatch(Files::exists);

            // when
            matchdayService.deleteMatchday(id);

            // then
            assertThat(List.of(raceFolder, trailer, broadcast)).as("the files of the deleted matchday").noneMatch(Files::exists);
            assertThat(otherTrailer).as("another matchday's trailer").exists();
        } finally {
            for (var folder : List.of(trailer, broadcast, otherTrailer)) FileSystemUtils.deleteRecursively(folder);
        }
    }

    @Test
    void givenSeasonWithGraphicsAndTeamLogo_whenDeletingTheSeason_thenAllFoldersAreRemoved() throws Exception {
        // given
        var season = helper.createSeason("T-SFC-" + UUID.randomUUID(), 2031, 1);
        var raceScoring = helper.getRaceScoring(season);
        var matchScoring = helper.getMatchScoring(season);
        season.addTeam(fixture.homeTeam());
        var saved = seasons.saveAndFlush(season);
        UUID seasonTeam = saved.getSeasonTeams().getFirst().getId();
        UUID graphic = infoGraphics.create(saved.getId(), InfoGraphicContent.of("Test", null, null, "One"), false).getId();
        var folders = List.of(folderWithFile("/uploads/broadcast/seasons/" + saved.getId(), "standings.png"),
                folderWithFile("/uploads/team-cards/" + saved.getId(), "T.png"),
                folderWithFile("/uploads/season-teams/" + seasonTeam, "logo.png"),
                folderWithFile("/uploads/broadcast/info-graphics/" + graphic, "a.png"));
        try {
            // when
            seasonService.delete(saved.getId());

            // then
            assertThat(folders).as("the files of the deleted season").noneMatch(Files::exists);
        } finally {
            if (seasons.existsById(saved.getId())) {
                helper.deleteSeasonCascade(saved);
            } else {
                raceScorings.delete(raceScoring);
                matchScorings.delete(matchScoring);
            }
            for (var folder : folders) FileSystemUtils.deleteRecursively(folder);
        }
    }

    @Test
    void givenSharedLogo_whenDeletingTeams_thenTheFileGoesWithItsLastTeam() {
        // given
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        UUID parent = helper.createTeam("T-SFC-P-" + suffix, "sp" + suffix).getId();
        UUID sub = helper.createSubTeam("T-SFC-S-" + suffix, "ss" + suffix, teams.findById(parent).orElseThrow()).getId();
        teamService.uploadLogo(parent, png("logo.png"));
        String logo = teams.findById(parent).orElseThrow().getLogoUrl();
        try {
            // when
            teamService.removeSubTeam(parent, sub);

            // then
            assertThat(files.exists(logo)).as("the parent still shows the shared logo").isTrue();

            // when
            rolledBack(() -> teamService.delete(parent));

            // then
            assertThat(files.exists(logo)).as("a rollback keeps the logo").isTrue();

            // when
            teamService.delete(parent);

            // then
            assertThat(files.exists(logo)).as("no team shows the logo any more").isFalse();
        } finally {
            files.delete(logo);
            for (UUID id : List.of(sub, parent)) if (teams.existsById(id)) teams.deleteById(id);
        }
    }

    @Test
    void givenSubTeamWithItsOwnLogo_whenRemovingIt_thenTheLogoIsRemoved() {
        // given
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        UUID sub = helper.createSubTeam("T-SFC-O-" + suffix, "so" + suffix, teams.findById(fixture.homeTeam().getId()).orElseThrow()).getId();
        teamService.uploadLogo(sub, png("own.png"));
        String logo = teams.findById(sub).orElseThrow().getLogoUrl();
        try {
            // when
            teamService.removeSubTeam(fixture.homeTeam().getId(), sub);

            // then
            assertThat(files.exists(logo)).as("the sub-team's own logo").isFalse();
        } finally {
            files.delete(logo);
            if (teams.existsById(sub)) teams.deleteById(sub);
        }
    }

    @Test
    void givenUploadedAttachment_whenTheTransactionRollsBack_thenTheFileIsRemoved() throws Exception {
        // when
        rolledBack(() -> attachmentService.uploadAttachment(raceId, png("test.png")));

        // then
        assertThat(filesIn(raceFolder)).as("no file without a row").isEmpty();
    }

    @Test
    void givenAttachment_whenItsDeletionRollsBack_thenTheFileStaysUntilACommit() {
        // given
        attachmentService.uploadAttachment(raceId, png("test.png"));
        var attachment = attachmentsOfRace().getFirst();

        // when
        rolledBack(() -> attachmentService.deleteAttachment(attachment.getId()));

        // then
        assertThat(files.exists(attachment.getUrl())).as("a rollback keeps the file").isTrue();

        // when
        attachmentService.deleteAttachment(attachment.getId());

        // then
        assertThat(files.exists(attachment.getUrl())).as("a commit removes the file").isFalse();
    }

    @Test
    void givenCarAndTrackThumbnail_whenTheirDeletionRollsBack_thenTheFilesStayUntilACommit() {
        // given
        UUID car = cars.save(new Car("T-SFC", "Car " + UUID.randomUUID())).getId();
        UUID track = tracks.save(new Track("T-SFC " + UUID.randomUUID(), "Test")).getId();
        carService.uploadImage(car, png("car.png"));
        trackService.uploadImage(track, png("track.png"));
        String carImage = cars.findById(car).orElseThrow().getImageUrl();
        String trackImage = tracks.findById(track).orElseThrow().getImageUrl();

        // when
        rolledBack(() -> carService.delete(car));
        rolledBack(() -> trackService.delete(track));

        // then
        assertThat(files.exists(carImage)).as("a rollback keeps the car image").isTrue();
        assertThat(files.exists(trackImage)).as("a rollback keeps the track image").isTrue();

        // when
        carService.delete(car);
        trackService.delete(track);

        // then
        assertThat(files.exists(carImage)).as("a commit removes the car image").isFalse();
        assertThat(files.exists(trackImage)).as("a commit removes the track image").isFalse();
    }

    private List<RaceAttachment> attachmentsOfRace() {
        return attachments.findAll().stream().filter(attachment -> raceId.equals(attachment.getRace().getId())).toList();
    }

    private void rolledBack(Runnable action) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            action.run();
            status.setRollbackOnly();
        });
    }

    private Path folderWithFile(String url, String name) throws Exception {
        var folder = Files.createDirectories(files.resolve(url));
        Files.write(folder.resolve(name), PNG);
        return folder;
    }

    private static List<Path> filesIn(Path folder) throws Exception {
        if (!Files.exists(folder)) return List.of();
        try (var entries = Files.list(folder)) {
            return entries.toList();
        }
    }

    private static MockMultipartFile png(String name) {
        return new MockMultipartFile("file", name, "image/png", PNG);
    }
}
