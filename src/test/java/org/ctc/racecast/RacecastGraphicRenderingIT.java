package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.anyString;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.ctc.TestHelper;
import org.ctc.admin.service.PlaywrightScreenshotter;
import org.ctc.admin.service.TeamCardRenderer;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PickSessionEpoch;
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
    @MockitoBean TeamCardRenderer cardRenderer;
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
    @Autowired PickSessionEpoch epoch;
    @Value("${app.upload-dir:uploads}") String uploadDir;

    String prefix;
    Season season;
    UUID raceId;
    String ref;
    final List<Team> createdTeams = new ArrayList<>();
    final List<Driver> createdDrivers = new ArrayList<>();
    final List<Path> created = new ArrayList<>();
    final AtomicInteger screenshots = new AtomicInteger();
    final AtomicReference<Boolean> inTransaction = new AtomicReference<>();
    final List<Boolean> cardsInTransaction = java.util.Collections.synchronizedList(new ArrayList<>());
    volatile CountDownLatch gate = new CountDownLatch(0);

    @BeforeEach
    void pairing() throws IOException {
        when(cardRenderer.render(anyString())).thenAnswer(call -> {
            cardsInTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
            return PNG;
        });
        when(screenshotter.apply(anyString())).thenAnswer(call -> {
            screenshots.incrementAndGet();
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            gate.await(10, TimeUnit.SECONDS);
            return PNG;
        });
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
        gate.countDown();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(graphics::idle);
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
        // when
        var draft = receiveComplete();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft, 1).isPresent());
        assertThat(inTransaction.get()).as("Playwright never holds a database connection").isFalse();
        assertThat(cardsInTransaction).as("neither for the two team cards").containsExactly(false, false);
    }

    @Test
    void givenRenderInProgress_whenManyRevisionsArrive_thenNoneIsRejectedAndOnlyTheLatestIsRendered() {
        // given
        gate = new CountDownLatch(1);
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> screenshots.get() == 1);

        // when
        for (int revision = 2; revision <= 10; revision++) receiveComplete();
        assertThatNoException().as("a full render queue never fails the result post").isThrownBy(() -> {
            for (int i = 0; i < 40; i++) graphics.onDraftReceived(new RacecastResultService.DraftReceived(draft, 10));
        });
        gate.countDown();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(graphics::idle);
        assertThat(screenshots.get()).as("the queued revisions collapse into the latest one").isEqualTo(2);
        assertThat(graphics.graphic(draft, 10)).isPresent();
        assertThat(graphics.graphic(draft, 1)).as("a revision that was outdated when stored is removed").isEmpty();
    }

    @Test
    void givenRenderedDraft_whenDiscarded_thenItsGraphicsAreDeleted() {
        // given
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft, 1).isPresent());

        // when
        results.discard(draft);

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(graphics.graphic(draft, 1)).as("a discarded draft leaves no file behind").isEmpty());
    }

    @Test
    void givenRenderInProgress_whenTheDraftIsDiscarded_thenNoFileRemains() {
        // given
        gate = new CountDownLatch(1);
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> screenshots.get() == 1);

        // when
        results.discard(draft);
        gate.countDown();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(graphics::idle);
        assertThat(graphics.graphic(draft, 1)).as("a render finishing after the discard keeps nothing").isEmpty();
    }

    @Test
    void givenRenderedRevision_whenANewerRevisionCannotBeDrawn_thenTheOlderGraphicIsRemoved() {
        // given
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft, 1).isPresent());

        // when
        results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "x", "Nobody Known")));

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(graphics.graphic(draft, 1)).as("an outdated graphic is not served").isEmpty());
    }

    @Test
    void givenOpenDraftWhoseGraphicIsMissing_whenRenderingMissing_thenItIsDrawnAgain() throws IOException {
        // given
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft, 1).isPresent());
        Files.delete(graphics.graphic(draft, 1).orElseThrow());

        // when
        graphics.renderMissing();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(graphics.graphic(draft, 1)).as("a restart redraws the current revision").isPresent());
    }

    @Test
    void givenRestoreInProgress_whenADraftArrives_thenNothingIsWrittenUntilTheRestoreEnds() {
        // given
        assertThat(imports.tryLock()).isTrue();
        try {
            // when
            var draft = receiveComplete();

            // then
            Awaitility.await().during(Duration.ofMillis(750)).atMost(Duration.ofSeconds(3))
                    .until(() -> graphics.graphic(draft, 1).isEmpty());
            imports.unlock();
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft, 1).isPresent());
        } finally {
            imports.unlock();
        }
    }

    @Test
    void givenRestoreThatReplacesTheUploadTree_whenItCompletes_thenTheGraphicIsRedrawnInTheNewTree() throws IOException {
        // given
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> graphics.graphic(draft, 1).isPresent());
        assertThat(imports.tryLock()).isTrue();
        try {
            // when
            graphics.afterRestore(null);
            Files.delete(graphics.graphic(draft, 1).orElseThrow());
            imports.unlock();

            // then
            Awaitility.await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(graphics.graphic(draft, 1))
                            .as("the scan sees the restored tree, whatever order the restore listeners ran in").isPresent());
        } finally {
            imports.unlock();
        }
    }

    @Test
    void givenRestoreDuringRender_whenTheRenderFinishes_thenItIsDrawnAgainFromRestoredData() {
        // given
        gate = new CountDownLatch(1);
        var draft = receiveComplete();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> screenshots.get() == 1);

        // when
        epoch.afterRestore(null);
        gate.countDown();

        // then
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(graphics::idle);
        assertThat(screenshots.get()).as("data read before a restore is never stored").isEqualTo(2);
        assertThat(graphics.graphic(draft, 1)).isPresent();
    }

    private UUID receiveComplete() {
        results.receive(body(row(1, "h1", prefix + "_H1"), row(2, "a1", prefix + "_A1")));
        return drafts.findByRaceId(raceId).orElseThrow().getId();
    }

    private ResultBody body(ResultBody.Row... rows) {
        return new ResultBody(1, ref, raceId.toString(), null, null, null, List.of(rows));
    }

    private static ResultBody.Row row(int pos, String entry, String driver) {
        return new ResultBody.Row(pos, entry, driver, null, true, "finished");
    }
}
