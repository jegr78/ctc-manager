package org.ctc.e2e;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.ctc.TestHelper;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveTelemetryMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

@Tag("e2e")
class ArrangePositionsE2ETest extends PlaywrightConfig {
	@Autowired private TestHelper helper;
	@Autowired private TransactionTemplate tx;
	@Autowired private SeasonRepository seasons;
	@Autowired private TeamRepository teams;
	@Autowired private DriverRepository drivers;
	@Autowired private RaceRepository races;
	@Autowired private RaceLineupRepository lineups;
	@Autowired private LiveTelemetryMemory telemetry;
	@Autowired private LiveEntryService entries;

	private final String id = UUID.randomUUID().toString().substring(0, 6);
	private TestHelper.SeasonFixture fixture;
	private UUID raceId;
	private List<UUID> driverIds;

	@BeforeEach
	void setUp() {
		fixture = tx.execute(status -> helper.createFullSeasonFixture("Test_Arrange_" + id));
		raceId = fixture.race().getId();
		driverIds = tx.execute(status -> {
			var race = races.findById(raceId).orElseThrow();
			race.getMatchday().getPhase().getRaceScoring().setRacePoints("25,20,16,12");
			return List.of("A", "B", "C", "D").stream().map(name -> {
				var driver = helper.createDriver(name(name), name);
				lineups.save(new RaceLineup(race, driver, "AB".contains(name) ? race.getHomeTeam() : race.getAwayTeam()));
				return driver.getId();
			}).toList();
		});
		setupPage();
		page.setViewportSize(1440, 1000);
	}

	@AfterEach
	void tearDown() {
		teardownPage();
		entries.clear(raceId);
		tx.executeWithoutResult(status -> {
			helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
			seasons.flush();
			drivers.deleteAllById(driverIds);
			teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId()));
		});
	}

	@Test
	void givenNewResults_whenArrangingQualiAndRace_thenPositionsAndPointsFollowAndAreSaved() {
		// given
		page.navigate(url("/admin/races/" + raceId + "/results"));
		page.getByLabel("Quali", new Page.GetByLabelOptions().setExact(true)).check();

		// when
		for (var name : List.of("C", "C", "D")) up(name).click();

		// then
		assertOrder("C", "A", "D", "B");
		assertPositions("quali", "1", "2", "3", "4");
		assertPositions("race", "3", "1", "4", "2");
		assertThat(up("C")).isDisabled();
		assertThat(down("B")).isDisabled();

		// when
		copyQuali();

		// then
		assertThat(page.getByLabel("Race", new Page.GetByLabelOptions().setExact(true))).isChecked();
		assertPositions("race", "1", "2", "3", "4");
		assertThat(row("C").locator(".points-breakdown")).containsText("25R");

		// when
		up("A").click();

		// then
		assertOrder("A", "C", "D", "B");
		assertThat(down("A")).isFocused();
		assertThat(status()).containsText(name("A") + " moved to position 1");
		assertThat(row("A").locator(".points-breakdown")).containsText("25R");
		assertThat(row("A").locator("[data-position=quali]")).hasValue("2");

		// when
		row("B").locator("[data-position-handle]").dragTo(row("C"), new Locator.DragToOptions().setTargetPosition(20, 3));

		// then
		assertOrder("A", "B", "C", "D");
		assertPositions("race", "1", "2", "3", "4");
		page.screenshot(new Page.ScreenshotOptions().setPath(Path.of(".screenshots/arrange-results.png")).setFullPage(true));

		// when
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save Results")).click();

		// then
		assertThat(page.locator("body")).containsText("Results saved");
		assertOrder("A", "B", "C", "D");
		assertPositions("quali", "2", "4", "1", "3");
	}

	@Test
	void givenDnsAndAnOpenPosition_whenArranging_thenTheGapStaysUntilEveryDriverIsPlaced() {
		// given
		page.navigate(url("/admin/races/" + raceId + "/results"));
		row("D").locator(".outcome-input").selectOption("DNS");
		row("A").locator("[data-position=race]").fill("1");
		row("B").locator("[data-position=race]").fill("3");
		row("C").locator("[data-position=race]").fill("");
		assertThat(up("D")).isDisabled();

		// when
		up("B").click();

		// then
		assertOrder("B", "A", "C", "D");
		assertPositions("race", "1", "3", "");

		// when
		up("C").click();

		// then
		assertOrder("B", "C", "A", "D");
		assertPositions("race", "1", "2", "3");
	}

	@Test
	void givenQualifyingOnTheLivePage_whenUsedForTheRace_thenManualModeStartsInThatOrder() {
		// given
		page.navigate(url("/admin/races/" + raceId + "/live"));
		assertThat(page.locator("[data-telemetry-hint]")).isVisible();
		assertThat(up("A")).isDisabled();
		copyQuali();
		assertThat(status()).hasText("Enter the qualifying positions first.");
		page.getByLabel("Quali", new Page.GetByLabelOptions().setExact(true)).check();
		for (var name : List.of("D", "B", "A", "C")) up(name).click();

		// when
		copyQuali();

		// then
		assertThat(page.getByLabel("Manual", new Page.GetByLabelOptions().setExact(true))).isChecked();
		assertThat(page.locator("[data-telemetry-hint]")).isHidden();
		assertPositions("race", "1", "2", "3", "4");

		// when
		down("D").click();
		page.screenshot(new Page.ScreenshotOptions().setPath(Path.of(".screenshots/arrange-live.png")).setFullPage(true));
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save live positions")).click();

		// then
		assertThat(page.locator(".alert-success")).containsText("Live positions saved.");
		assertOrder("B", "D", "A", "C");
		assertPositions("quali", "2", "1", "3", "4");
	}

	@Test
	void givenTelemetryOrder_whenArrangingItManually_thenTheShownPositionsAreTheStart() {
		// given
		telemetry.remember(raceId, Map.of(driverIds.get(2), 1, driverIds.get(0), 2, driverIds.get(3), 3, driverIds.get(1), 4), Set.of(), false, null);
		page.navigate(url("/admin/races/" + raceId + "/live"));
		assertOrder("C", "A", "D", "B");
		assertPositions("race", "", "", "", "");

		// when
		page.getByLabel("Manual", new Page.GetByLabelOptions().setExact(true)).check();
		up("D").click();

		// then
		assertOrder("C", "D", "A", "B");
		assertPositions("race", "1", "2", "3", "4");
	}

	private String name(String driver) { return "T-Arr" + driver + "-" + id; }

	private Locator rows() { return page.locator("[data-position-list] tr"); }

	private Locator row(String driver) { return page.locator("tr[data-driver-name='" + name(driver) + "']"); }

	private Locator up(String driver) { return row(driver).locator("[data-position-up]"); }

	private Locator down(String driver) { return row(driver).locator("[data-position-down]"); }

	private Locator status() { return page.locator("[data-position-status]"); }

	private void copyQuali() {
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Use quali order for race")).click();
	}

	private void assertOrder(String... names) {
		for (int i = 0; i < names.length; i++) assertThat(rows().nth(i)).hasAttribute("data-driver-name", name(names[i]));
	}

	private void assertPositions(String kind, String... positions) {
		for (int i = 0; i < positions.length; i++) assertThat(rows().nth(i).locator("[data-position=" + kind + "]")).hasValue(positions[i]);
	}
}
