package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.ctc.TestHelper;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.testsupport.SitegenTestDir;
import org.ctc.testsupport.StatisticsFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Tag("e2e")
@Import(PublicStatisticsE2ETest.PublicFiles.class)
class PublicStatisticsE2ETest extends PlaywrightConfig {

	private static final Path ROOT = SitegenTestDir.create("public-statistics").resolve("site");
	private static final Path EVIDENCE = Path.of("target/failsafe-reports/public-statistics");

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private StatisticsFixture fixtures;
	@Autowired private TestHelper helper;

	private StatisticsFixture.Fixture fixture;
	private String snapshot;
	private String outputDir;
	private boolean includeTestSeasons;

	@BeforeEach
	void generate() throws IOException {
		outputDir = properties.getOutputDir();
		includeTestSeasons = properties.isIncludeTestSeasons();
		properties.setOutputDir(ROOT.toString());
		properties.setIncludeTestSeasons(true);
		fixture = fixtures.create(null);
		var result = generator.generate();
		assertThat(result.getErrors()).isEmpty();
		snapshot = result.getSnapshot().id().toString();
		Files.createDirectories(EVIDENCE);
	}

	@AfterEach
	void restore() {
		teardownPage();
		properties.setOutputDir(outputDir);
		properties.setIncludeTestSeasons(includeTestSeasons);
		helper.deleteCreated();
	}

	@Test
	void givenAllSeasons_whenChoosingASeason_thenItsPageOpensAndTheWayBackShowsAllAgain() {
		// given
		setupPage();
		page.navigate(site("statistics.html"));
		var choice = page.getByLabel("Season", new Page.GetByLabelOptions().setExact(true));
		assertThat(page.locator(".st-seasons")).isHidden();

		// when
		choice.selectOption(new com.microsoft.playwright.options.SelectOption().setLabel(fixture.later().title()));

		// then
		assertThat(page).hasURL(site("statistics.html"));

		// when
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Show").setExact(true)).click();

		// then
		assertThat(page).hasURL(site(later()));
		assertThat(page.locator(".st-figures dd").first()).hasText("14");
		assertThat(choice.locator("option:checked")).hasText(fixture.later().title());

		// when
		page.goBack();

		// then
		assertThat(page).hasURL(site("statistics.html"));
		assertThat(choice.locator("option:checked")).hasText("All seasons");
	}

	@Test
	void givenTwoLists_whenSearchingAndPagingOne_thenTheOtherStaysAsItIs() {
		// given
		setupPage();
		page.navigate(site(later()));
		var cars = listing("cars");
		var tracks = listing("tracks");
		assertThat(status(cars)).hasText("1 to 10 of 12 cars");

		// when
		control(cars, "Next").click();

		// then
		assertThat(status(cars)).hasText("11 to 12 of 12 cars");
		assertThat(rows(cars)).hasCount(2);
		assertThat(cars.locator(".directory-pager [aria-current=page]")).isFocused();
		assertThat(cars.locator(".directory-pager [aria-current=page]")).isInViewport();
		assertThat(control(cars, "Next")).isDisabled();
		assertThat(cars.locator(".directory-pager [aria-current=page]")).hasText("2");
		assertThat(status(tracks)).hasText("1 to 10 of 12 tracks");

		// when
		cars.getByRole(AriaRole.SEARCHBOX).fill("gr.4");

		// then
		assertThat(status(cars)).hasText("5 cars");
		assertThat(cars.locator(".directory-pager")).isHidden();
		assertThat(rows(tracks)).hasCount(10);

		// when
		cars.getByRole(AriaRole.SEARCHBOX).fill("nothing like this");

		// then
		assertThat(status(cars)).hasText("0 cars");
		assertThat(cars.locator(".st-nothing")).isVisible();
	}

	@Test
	void givenAPhone_whenPagingAList_thenItsStartIsAtTheTopAtOnceAndTheFocusStaysOnThePageNumber() {
		// given
		setupPage();
		page.setViewportSize(390, 500);
		page.navigate(site(later()));
		var cars = listing("cars");

		for (var step : new String[] {"Next", "Previous"}) {
			// when
			control(cars, step).click();

			// then
			assertThat(((Number) cars.locator(".st-tools").evaluate("tools => tools.getBoundingClientRect().top")).doubleValue()).as("top after " + step).isBetween(0.0, 24.0);
			assertThat(cars.locator(".directory-pager [aria-current=page]")).hasText(step.equals("Next") ? "2" : "1");
			assertThat(cars.locator(".directory-pager [aria-current=page]")).isFocused();
		}
		assertThat(cars.locator(".directory-pager")).not().isInViewport();
	}

	@Test
	void givenACar_whenUnfoldingItByKeyboard_thenItsRacesLeadToTheMatch() {
		// given
		setupPage();
		page.navigate(site(later()));
		var car = rows(listing("cars")).first();
		assertThat(car.locator("details a").first()).isHidden();

		// when
		car.locator("summary").focus();
		page.keyboard().press("Enter");

		// then
		assertThat(car.locator("details a")).hasCount(3);
		assertThat(car.locator("details a").first()).isVisible();

		// when
		car.locator("details a").last().click();

		// then
		assertThat(page).hasURL(site("season/" + fixture.later().getId() + "/matchday/" + fixture.playoffRace().getMatchday().getId() + ".html#race-"
				+ fixture.playoffRace().getId()));
		assertThat(page.locator("[id='race-" + fixture.playoffRace().getId() + "']")).isInViewport();
	}

	@Test
	void givenAChart_whenMovingWithTheKeyboard_thenTheTooltipNamesTheFocusedValue() {
		// given
		setupPage();
		page.navigate(site(later()));
		var heat = page.locator(".st-heat").first();
		assertThat(heat.locator("[tabindex='0']")).hasCount(1);

		// when
		heat.locator("[tabindex='0']").focus();

		// then
		assertThat(tip()).hasText("Early Dawn, Sunny: 0 races");
		assertThat(heat.locator("td").first()).hasAttribute("aria-describedby", "statistics-tip");
		assertThat(tip()).hasAttribute("role", "tooltip");

		// when
		page.keyboard().press("ArrowDown");
		page.keyboard().press("ArrowRight");

		// then
		assertThat(tip()).hasText("Dawn, Cloudy: 2 races");
		assertThat(heat.locator("[tabindex='0']")).isFocused();

		// when
		page.keyboard().press("Escape");

		// then
		assertThat(tip()).isHidden();

		// when
		page.locator(".st-donut circle").first().focus();

		// then
		assertThat(tip()).containsText("Sunny: ");
		assertThat(page.locator(".st-donut circle").first()).not().hasAttribute("aria-describedby", "statistics-tip");
	}

	@Test
	void givenAPointer_whenOverAValueOrTappingIt_thenTheTooltipStaysInsideThePage() {
		// given
		try (var visitor = browser.newContext(new Browser.NewContextOptions().setViewportSize(390, 900).setHasTouch(true))) {
			page = visitor.newPage();
			page.navigate(site(later()));

			// when
			page.locator(".st-heat-teams td").last().tap();

			// then
			assertThat(tip()).hasText(fixture.bravo().getShortName() + ", All: 5 of 14 races won");
			assertThat((Boolean) tip().evaluate("tip => tip.getBoundingClientRect().left >= 0 && tip.getBoundingClientRect().right <= innerWidth")).isTrue();

			// when
			page.locator(".st-bars li").first().hover();

			// then
			assertThat(tip()).hasText("Gr.3: 8 races, 62%");
		}
	}

	@Test
	void givenAFilteredList_whenReturningFromAMatch_thenSearchAndPageOfBothListsAreBack() {
		// given
		setupPage();
		page.navigate(site(later()));
		control(listing("tracks"), "Next").click();
		listing("cars").getByRole(AriaRole.SEARCHBOX).fill("CAR");
		control(listing("cars"), "Next").click();

		// when
		rows(listing("cars")).last().locator("summary").click();
		rows(listing("cars")).last().locator("details a").first().click();
		assertThat(page.locator(".statistics")).hasCount(0);
		page.goBack();

		// then
		assertThat(listing("cars").getByRole(AriaRole.SEARCHBOX)).hasValue("CAR");
		assertThat(status(listing("cars"))).hasText("11 to 12 of 12 cars");
		assertThat(status(listing("tracks"))).hasText("11 to 12 of 12 tracks");

		// when
		page.navigate(site(later() + "?cars-page=99&tracks-page=-1"));

		// then
		assertThat(status(listing("cars"))).hasText("11 to 12 of 12 cars");
		assertThat(status(listing("tracks"))).hasText("1 to 10 of 12 tracks");
	}

	@Test
	void givenATurkishBrowserAndAccents_whenSearching_thenTheRowIsFound() {
		try (var visitor = browser.newContext(new Browser.NewContextOptions().setLocale("tr-TR"))) {
			// given
			page = visitor.newPage();
			page.navigate(site(later()));

			for (var query : new String[] {"TEST RING", "tést ríng"}) {
				// when
				listing("tracks").getByRole(AriaRole.SEARCHBOX).fill(query);

				// then
				assertThat(status(listing("tracks"))).hasText("1 to 10 of 12 tracks");
			}
		}
	}

	@Test
	void givenAnAddressWithASection_whenOpened_thenTheSectionIsAtTheTop() {
		// given
		setupPage();
		page.setViewportSize(1440, 500);

		// when
		page.navigate(site(later() + "#tracks"));

		// then
		assertThat(status(listing("tracks"))).hasText("1 to 10 of 12 tracks");
		page.waitForFunction("Math.abs(document.getElementById('tracks').getBoundingClientRect().top - 20) < 3");
	}

	@Test
	void givenAnOpenTooltip_whenThePointerLeavesThePage_thenItIsHidden() {
		// given
		setupPage();
		// Tall enough that hovering does not scroll, which would hide the tooltip.
		page.setViewportSize(1440, 3000);
		page.navigate(site(later()));
		page.locator(".st-bars li").first().hover();
		assertThat(tip()).isVisible();

		// when
		page.locator("html").dispatchEvent("pointerleave");

		// then
		assertThat(tip()).isHidden();
	}

	@Test
	void givenNoJavaScript_whenOpened_thenSeasonsRowsAndRacesAreReachable() {
		try (var visitor = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
			// given
			page = visitor.newPage();
			page.navigate(site("statistics.html"));
			assertThat(page.locator(".st-season")).isHidden();

			// when
			assertThat(page.locator(".st-seasons a").first()).isHidden();
			page.locator(".st-seasons summary").click();
			page.locator(".st-seasons a", new Page.LocatorOptions().setHasText(fixture.later().title())).click();

			// then
			assertThat(page).hasURL(site(later()));
			assertThat(rows(listing("cars"))).hasCount(12);
			assertThat(listing("cars").locator(".st-tools, .directory-pager").locator("visible=true")).hasCount(0);

			// when
			rows(listing("cars")).last().locator("summary").click();

			// then
			assertThat(rows(listing("cars")).last().locator("details a")).isVisible();
		}
	}

	@Test
	void givenThePrivatePreview_whenPagingAndChoosingASeason_thenBothWork() {
		// given
		setupPage();
		page.navigate(url("/admin/site-preview/" + snapshot + "/" + later()));

		// when
		control(listing("tracks"), "Next").click();

		// then
		assertThat(status(listing("tracks"))).hasText("11 to 12 of 12 tracks");

		// when
		page.locator(".st-season select").selectOption(new com.microsoft.playwright.options.SelectOption().setLabel("All seasons"));
		page.locator(".st-season button").click();

		// then
		assertThat(page).hasURL(url("/admin/site-preview/" + snapshot + "/statistics.html"));
	}

	@ParameterizedTest
	@ValueSource(ints = {1440, 390})
	void givenDesktopOrPhone_whenOpened_thenEverythingFitsAndControlsAreLargeEnough(int width) {
		// given
		setupPage();
		page.setViewportSize(width, 900);

		for (var name : new String[] {"statistics.html", later(), "season/" + fixture.empty().getId() + "/statistics.html"}) {
			// when
			page.navigate(site(name));
			page.locator(".st-table summary, .st-item summary").all().stream().filter(Locator::isVisible).limit(3).forEach(Locator::click);

			// then
			assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth <= innerWidth")).as("no overflow of " + name).isTrue();
			assertThat(page.locator("""
					.statistics select, .statistics input, .statistics button, .statistics summary, .st-jump a""" + (width == 390 ? ", .st-tops a, .st-item a, .st-all a" : ""))
					.locator("visible=true").evaluateAll("controls => controls.filter(control => control.getBoundingClientRect().height < 44).map(control => control.outerHTML)"))
					.as("touch targets of " + name).isEqualTo(java.util.List.of());
			page.screenshot(new Page.ScreenshotOptions().setPath(EVIDENCE.resolve(name.replace('/', '-') + "-" + width + ".png")).setFullPage(true));
		}
	}

	private String later() { return "season/" + fixture.later().getId() + "/statistics.html"; }

	private Locator tip() { return page.locator("#statistics-tip"); }

	private Locator listing(String id) { return page.locator("#" + id + " + .st-listing"); }

	private static Locator rows(Locator listing) { return listing.locator(".st-item:visible"); }

	private static Locator status(Locator listing) { return listing.getByRole(AriaRole.STATUS); }

	private static Locator control(Locator listing, String name) {
		return listing.locator(".directory-pager").getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
	}

	private String site(String name) { return url("/public-statistics/" + name); }

	@TestConfiguration
	static class PublicFiles implements WebMvcConfigurer {
		@Override
		public void addResourceHandlers(ResourceHandlerRegistry registry) {
			registry.addResourceHandler("/public-statistics/**").addResourceLocations(ROOT.toUri().toString() + "/", ROOT.toUri().toString());
		}
	}
}
