package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.ReducedMotion;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LiveMode;
import org.ctc.live.LiveTelemetryMemory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("e2e")
class LiveEntryE2ETest extends PlaywrightConfig {

    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired LiveTelemetryMemory telemetry;
    @Autowired LiveEntryService entries;

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenAdminEntersPositions_whenSaving_thenScoreUpdates(int width) {
        // given
        var prefix = "Test_LiveE2E" + UUID.randomUUID().toString().substring(0, 6);
        var fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        var raceId = fixture.race().getId();
        var driverIds = tx.execute(status -> {
            var race = races.findById(raceId).orElseThrow();
            var home = helper.createDriver(prefix + "_H", "Home");
            var away = helper.createDriver(prefix + "_A", "Away");
            lineups.saveAllAndFlush(List.of(new RaceLineup(race, home, race.getHomeTeam()),
                    new RaceLineup(race, away, race.getAwayTeam())));
            return List.of(home.getId(), away.getId());
        });
        var home = fixture.homeTeam().getShortName();
        var away = fixture.awayTeam().getShortName();
        try (var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(width, 1000)
                .setReducedMotion(ReducedMotion.REDUCE))) {
            var live = context.newPage();
            live.navigate(url("/admin/races/" + raceId));
            live.getByText("Live positions", new Page.GetByTextOptions().setExact(true)).click();
            assertThat(live.locator("#live-copy")).isVisible();

            // when
            live.getByLabel("Race position of " + prefix + "_H").fill("2");
            live.getByLabel("Race position of " + prefix + "_A").fill("1");
            live.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save live positions")).click();

            // then
            assertThat(live.locator(".alert-success")).containsText("Live positions saved.");
            assertThat(live.locator("#live-leg-score")).hasText(home + " 17 : 20 " + away);
            assertThat(live.locator("#live-chat-line")).hasText("Provisional: " + home + " 17 : 20 " + away + " · Race 1");
            assertThat((Boolean) live.evaluate("document.documentElement.scrollWidth <= innerWidth"))
                    .as("the page fits the viewport").isTrue();
            var firstRaceInput = live.locator("#live-table tbody tr").first().locator("input[data-live-input='race']").boundingBox();
            assertThat(firstRaceInput.x >= 0 && firstRaceInput.x + firstRaceInput.width <= width)
                    .as("the first row's race entry is visible without horizontal scrolling").isTrue();
            live.screenshot(new Page.ScreenshotOptions().setPath(Path.of(".screenshots/live-entry-" + width + ".png"))
                    .setFullPage(true));

            // when
            telemetry.remember(raceId, Map.of(driverIds.get(0), 1), Set.of(), false, null);

            // then
            var polled = new LocatorAssertions.HasTextOptions().setTimeout(12_000);
            assertThat(live.locator("#live-leg-score")).hasText(home + " 20 : 17 " + away, polled);
            assertThat(live.locator("tr[data-driver-id='" + driverIds.get(1) + "'] [data-live='shift']"))
                    .hasText("P1 → P2", polled);
            assertThat(live.locator("tr[data-driver-id='" + driverIds.get(0) + "'] [data-live='shift']")).hasText("");
        } finally {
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
    void givenManualModeWithTelemetry_whenSelectingTelemetry_thenOnlyRowsWithoutSenderStayEditable() {
        // given
        var prefix = "Test_LiveMode" + UUID.randomUUID().toString().substring(0, 6);
        var fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        var raceId = fixture.race().getId();
        var driverIds = tx.execute(status -> {
            var race = races.findById(raceId).orElseThrow();
            var home = helper.createDriver(prefix + "_H", "Home");
            var away = helper.createDriver(prefix + "_A", "Away");
            lineups.saveAllAndFlush(List.of(new RaceLineup(race, home, race.getHomeTeam()),
                    new RaceLineup(race, away, race.getAwayTeam())));
            return List.of(home.getId(), away.getId());
        });
        entries.save(raceId, 0, LiveMode.MANUAL, List.of(new LiveEntryRow(driverIds.get(1), 2, null, false)));
        telemetry.remember(raceId, Map.of(driverIds.get(0), 1), Set.of(), false, null);
        try (var context = browser.newContext()) {
            var live = context.newPage();
            live.navigate(url("/admin/races/" + raceId + "/live"));
            var sending = live.getByLabel("Race position of " + prefix + "_H");
            var withoutSender = live.getByLabel("Race position of " + prefix + "_A");
            assertThat(sending).isEditable();

            // when
            live.getByLabel("Telemetry", new Page.GetByLabelOptions().setExact(true)).check();

            // then
            assertThat(sending).not().isEditable();
            assertThat(withoutSender).isEditable();

            // when
            live.getByLabel("Manual", new Page.GetByLabelOptions().setExact(true)).check();

            // then
            assertThat(sending).isEditable();

            // when
            live.route("**/state.json", route -> route.fulfill(new Route.FulfillOptions().setStatus(502)));

            // then
            assertThat(live.locator("#live-poll-note")).isVisible(new LocatorAssertions.IsVisibleOptions().setTimeout(12_000));

            // when
            live.unroute("**/state.json");

            // then
            assertThat(live.locator("#live-poll-note")).isHidden(new LocatorAssertions.IsHiddenOptions().setTimeout(12_000));
        } finally {
            entries.clear(raceId);
            telemetry.forget(raceId);
            tx.executeWithoutResult(status -> {
                helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
                seasons.flush();
                drivers.deleteAllById(driverIds);
                teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
            });
        }
    }
}
