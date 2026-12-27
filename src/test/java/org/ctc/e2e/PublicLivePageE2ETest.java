package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.ReducedMotion;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.ctc.TestHelper;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveShareService;
import org.ctc.live.repository.LiveShareTokenRepository;
import org.ctc.racecast.RacecastReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("e2e")
class PublicLivePageE2ETest extends PlaywrightConfig {

    @Autowired TestHelper helper;
    @Autowired LiveShareTokenRepository tokens;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired LiveEntryService entries;
    @Autowired LiveShareService shares;

    @ParameterizedTest
    @ValueSource(ints = {1920, 390})
    void givenSharedLink_whenAdminSavesPositions_thenPublicPageUpdatesWithinTenSeconds(int width) {
        // given
        var prefix = "Test_LivePub" + UUID.randomUUID().toString().substring(0, 6);
        var fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        var raceId = fixture.race().getId();
        var reference = RacecastReference.match(fixture.match().getId());
        var driverIds = tx.execute(status -> {
            var race = races.findById(raceId).orElseThrow();
            var homeTeam = race.getHomeTeam();
            var awayTeam = race.getAwayTeam();
            homeTeam.setPrimaryColor("#d32f2f");
            awayTeam.setPrimaryColor("#1976d2");
            var home = helper.createDriver(prefix + "_H", "Home");
            var away = helper.createDriver(prefix + "_A", "Away");
            lineups.saveAllAndFlush(List.of(new RaceLineup(race, home, homeTeam), new RaceLineup(race, away, awayTeam)));
            return List.of(home.getId(), away.getId());
        });
        var token = shares.issue(reference);
        var home = fixture.homeTeam().getShortName();
        var away = fixture.awayTeam().getShortName();
        int height = width > 1000 ? 1080 : 844;
        try (var viewer = browser.newContext(new Browser.NewContextOptions().setViewportSize(width, height)
                .setReducedMotion(ReducedMotion.REDUCE));
             var admin = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 1000))) {
            var paths = new CopyOnWriteArrayList<String>();
            var board = viewer.newPage();
            board.onRequest(request -> paths.add(URI.create(request.url()).getPath()));
            board.navigate(url("/live/" + token));
            assertThat(board.locator("#live-title")).containsText(home + " vs " + away);
            assertThat(board.locator("[data-score='leg'] .live-score__value")).hasText("0 : 0");

            // when
            var live = admin.newPage();
            live.navigate(url("/admin/races/" + raceId + "/live"));
            live.getByLabel("Race position of " + prefix + "_H").fill("1");
            live.getByLabel("Race position of " + prefix + "_A").fill("2");
            live.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save live positions")).click();
            assertThat(live.locator(".alert-success")).containsText("Live positions saved.");

            // then
            var polled = new LocatorAssertions.HasTextOptions().setTimeout(10_000);
            assertThat(board.locator("[data-score='leg'] .live-score__value")).hasText("20 : 17", polled);
            assertThat(board.locator("#live-rows tr").first().locator(".live-driver")).hasText(prefix + "_H");
            assertThat(board.locator("[data-score='leg'] .live-provisional")).hasText("Provisional");
            assertThat(board.locator("#live-updated")).not().hasText("–");
            assertThat((Boolean) board.evaluate("document.documentElement.scrollWidth <= innerWidth"))
                    .as("the page fits the viewport").isTrue();
            assertThat(paths).as("the page loads nothing outside /live, which is all Funnel publishes")
                    .isNotEmpty().allMatch(path -> path.startsWith("/live/"));
            board.screenshot(new Page.ScreenshotOptions()
                    .setPath(Path.of(".screenshots/live-board-" + width + ".png")).setFullPage(true));
        } finally {
            shares.revoke(reference);
            tokens.deleteAll();
            entries.clear(raceId);
            tx.executeWithoutResult(status -> {
                helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
                seasons.flush();
                drivers.deleteAllById(driverIds);
                teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
            });
        }
    }

    @Test
    void givenServerAnswersErrors_whenPolling_thenNoticeShowsUntilTheNextAnswer() {
        // given
        var prefix = "Test_LiveErr" + UUID.randomUUID().toString().substring(0, 6);
        var fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        var reference = RacecastReference.match(fixture.match().getId());
        var token = shares.issue(reference);
        try (var viewer = browser.newContext()) {
            var answers = new ConcurrentLinkedDeque<>(List.of(502, 429));
            var polls = new AtomicInteger();
            var board = viewer.newPage();
            board.route("**/state.json", route -> {
                polls.incrementAndGet();
                var status = answers.poll();
                if (status == null) route.resume();
                else route.fulfill(new Route.FulfillOptions().setStatus(status).setBody("")
                        .setHeaders(status == 429 ? Map.of("Retry-After", "60") : Map.of()));
            });
            board.clock().install();
            board.navigate(url("/live/" + token));

            // when
            board.clock().runFor(5_000);

            // then
            assertThat(board.locator("#live-notice")).hasText("Connection lost, retrying.");

            // when
            board.clock().runFor(5_000);
            assertThat(board.locator("#live-notice")).hasText("Too many requests, retrying shortly.");
            board.clock().runFor(55_000);

            // then
            assertThat(polls).as("the page waits as long as the server asks").hasValue(2);

            // when
            board.clock().runFor(5_000);

            // then
            assertThat(board.locator("#live-notice")).hasText("");
            assertThat(polls).hasValue(3);
        } finally {
            shares.revoke(reference);
            tokens.deleteAll();
            tx.executeWithoutResult(status -> {
                helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
                seasons.flush();
                teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
            });
        }
    }
}
