package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.ctc.TestHelper;
import org.ctc.admin.service.PlaywrightScreenshotter;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class RacecastGraphicRenderingIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};

    @MockitoBean PlaywrightScreenshotter screenshotter;
    @Autowired RacecastResultGraphics graphics;
    @Autowired RacecastResultService results;
    @Autowired RacecastResultDraftRepository drafts;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired TransactionTemplate tx;
    @Autowired ImportLockService imports;
    @Value("${app.upload-dir:uploads}") String uploadDir;

    String prefix;
    Season season;
    UUID raceId;
    String ref;
    final List<Team> createdTeams = new ArrayList<>();
    final List<Driver> createdDrivers = new ArrayList<>();
    final List<Path> created = new ArrayList<>();

    @BeforeEach
    void pairing() throws IOException {
        when(screenshotter.apply(anyString())).thenReturn(PNG);
        prefix = "Test_RcRender" + UUID.randomUUID().toString().substring(0, 6);
        tx.executeWithoutResult(status -> {
            var fixture = helper.createFullSeasonFixture(prefix);
            fixture.match().getRaces().add(fixture.race());
            season = fixture.season();
            raceId = fixture.race().getId();
            ref = RacecastReference.match(fixture.match().getId()).value();
            createdTeams.addAll(List.of(fixture.homeTeam(), fixture.awayTeam()));
            var home = helper.createDriver(prefix + "_H1", prefix + "H1");
            var away = helper.createDriver(prefix + "_A1", prefix + "A1");
            createdDrivers.addAll(List.of(home, away));
            lineups.save(new RaceLineup(fixture.race(), home, fixture.homeTeam()));
            lineups.save(new RaceLineup(fixture.race(), away, fixture.awayTeam()));
        });
        for (var team : createdTeams) {
            var card = Path.of(uploadDir, "team-cards", season.getId().toString(),
                    team.getShortName().replaceAll("[^a-zA-Z0-9._-]", "_") + ".png");
            Files.createDirectories(card.getParent());
            Files.write(card, PNG);
            created.add(card);
        }
    }

    @AfterEach
    void cleanUp() throws IOException {
        drafts.findByRaceId(raceId).ifPresent(draft -> {
            for (int revision = 1; revision <= draft.getRevision(); revision++) {
                graphics.graphic(draft.getId(), revision).ifPresent(created::add);
            }
            drafts.delete(draft);
        });
        helper.deleteSeasonCascade(seasons.findById(season.getId()).orElseThrow());
        drivers.deleteAll(createdDrivers);
        teams.deleteAll(createdTeams);
        for (var path : created) Files.deleteIfExists(path);
    }

    @Test
    void givenCommittedDraft_whenRendering_thenTheScreenshotRunsOutsideAnyTransaction() {
        // given
        var inTransaction = new AtomicReference<Boolean>();
        when(screenshotter.apply(anyString())).thenAnswer(call -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return PNG;
        });
        results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "a1", prefix + "_A1")));
        var draft = drafts.findByRaceId(raceId).orElseThrow();

        // when
        graphics.render(draft.getId(), draft.getRevision());

        // then
        assertThat(inTransaction.get()).as("Playwright never holds a database connection").isFalse();
        assertThat(graphics.graphic(draft.getId(), 1)).as("the graphic is built from committed data alone").isPresent();
    }

    @Test
    void givenRenderInProgress_whenManyRevisionsArrive_thenNoneIsRejectedAndOnlyTheLatestIsRendered() throws Exception {
        // given
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(screenshotter.apply(anyString())).thenAnswer(call -> {
            started.countDown();
            release.await(10, TimeUnit.SECONDS);
            return PNG;
        });
        results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "a1", prefix + "_A1")));
        var draft = drafts.findByRaceId(raceId).orElseThrow();
        assertThat(started.await(10, TimeUnit.SECONDS)).as("the first render started").isTrue();

        // when
        assertThatNoException().as("a full render queue never fails the result post").isThrownBy(() -> {
            for (int i = 0; i < 40; i++) graphics.onDraftReceived(new RacecastResultService.DraftReceived(draft.getId(), 1));
        });
        release.countDown();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft.getId(), 1).isPresent());
        verify(screenshotter, atMost(2)).apply(anyString());
    }

    @Test
    void givenRenderedDraft_whenDiscarded_thenItsGraphicsAreDeleted() {
        // given
        results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "a1", prefix + "_A1")));
        var draft = drafts.findByRaceId(raceId).orElseThrow();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft.getId(), 1).isPresent());

        // when
        results.discard(draft.getId());

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(graphics.graphic(draft.getId(), 1))
                        .as("a discarded draft leaves no file behind").isEmpty());
    }

    @Test
    void givenOpenDraftWhoseGraphicIsMissing_whenRenderingMissing_thenItIsDrawnAgain() throws IOException {
        // given
        results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "a1", prefix + "_A1")));
        var draft = drafts.findByRaceId(raceId).orElseThrow();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft.getId(), 1).isPresent());
        Files.delete(graphics.graphic(draft.getId(), 1).orElseThrow());

        // when
        graphics.renderMissing();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(graphics.graphic(draft.getId(), 1))
                        .as("a restart or restore redraws the current revision").isPresent());
    }

    @Test
    void givenRestoreInProgress_whenADraftArrives_thenNothingIsWrittenUntilTheRestoreEnds() {
        // given
        assertThat(imports.tryLock()).isTrue();
        try {
            // when
            results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "a1", prefix + "_A1")));
            var draft = drafts.findByRaceId(raceId).orElseThrow();

            // then
            Awaitility.await().during(Duration.ofMillis(750)).atMost(Duration.ofSeconds(3))
                    .until(() -> graphics.graphic(draft.getId(), 1).isEmpty());
            imports.unlock();
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft.getId(), 1).isPresent());
        } finally {
            imports.unlock();
        }
    }

    private ResultBody body(ResultBody.Row... rows) {
        return new ResultBody(1, ref, raceId.toString(), null, null, null, List.of(rows));
    }

    private static ResultBody.Row row(int pos, String entry, String driver) {
        return new ResultBody.Row(pos, entry, driver, null, true, "finished");
    }
}
