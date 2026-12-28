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
import java.util.regex.Pattern;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.testsupport.DirectoryFixture;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Tag("e2e")
@Import(PublicDirectoriesE2ETest.PublicFiles.class)
class PublicDirectoriesE2ETest extends PlaywrightConfig {

	private static final Path PARENT = SitegenTestDir.create("public-directories");
	private static final Path ROOT = PARENT.resolve("site");
	private static final Path EVIDENCE = Path.of("target/failsafe-reports/public-directories");

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private DirectoryFixture fixtures;

	private DirectoryFixture.Fixture fixture;
	private String snapshot;
	private String outputDir;
	private boolean includeTestSeasons;

	@BeforeEach
	void generate() throws IOException {
		outputDir = properties.getOutputDir();
		includeTestSeasons = properties.isIncludeTestSeasons();
		properties.setOutputDir(ROOT.toString());
		properties.setIncludeTestSeasons(true);
		fixture = fixtures.create();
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
		fixtures.delete(fixture);
	}

	@Test
	void givenManyDrivers_whenPagingAndFiltering_thenEachPageShowsItsPart() {
		// given
		setupPage();
		page.navigate(site("drivers.html"));
		assertThat(status()).hasText(Pattern.compile("1 to 25 of \\d+ drivers"));

		// when
		page.locator("#season-filter").selectOption(fixture.later().getId().toString());

		// then
		assertThat(status()).hasText("1 to 25 of 61 drivers");
		assertThat(rows()).hasCount(25);
		assertThat(pager().locator("[aria-current]")).hasText("1");
		assertThat(control("Previous")).isDisabled();

		// when
		control("Next").click();

		// then
		assertThat(status()).hasText("26 to 50 of 61 drivers");
		assertThat(rows().first().locator(".overview-row-name")).hasText(fixture.drivers().get(25).getPsnId());
		assertThat(pager().locator("[aria-current=page]")).hasText("2");
		assertThat(pager().locator("[aria-current=page]")).isFocused();
		assertThat(pager()).isInViewport();
		assertThat(pager().locator("[aria-current=page]")).hasCSS("outline-style", "solid");

		// when
		page.locator(".directory-pager").last().getByText("Previous").click();

		// then
		assertThat(status()).hasText("1 to 25 of 61 drivers");
		assertThat(pager().locator("[aria-current=page]")).isFocused();
		assertThat(pager()).isInViewport();

		// when
		pager().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Page 3")).click();

		// then
		assertThat(status()).hasText("51 to 61 of 61 drivers");
		assertThat(rows()).hasCount(11);
		assertThat(control("Next")).isDisabled();

		// when
		page.locator("#search-input").fill(fixture.echo().getShortName());

		// then
		assertThat(status()).hasText("1 driver");
		assertThat(rows().first().locator(".overview-row-name")).hasText(fixture.drivers().getFirst().getPsnId());
		assertThat(pager()).isHidden();

		// when
		page.locator("#directory-reset").click();

		// then
		assertThat(status()).hasText(Pattern.compile("1 to 25 of \\d+ drivers"));
		assertThat(page).hasURL(site("drivers.html"));
	}

	@ParameterizedTest
	@CsvSource({"drivers, 26 to 50 of 61 drivers, .overview-row:visible .overview-row-name", "teams, 26 to 30 of 30 teams, 'footer a[href*=archive]'"})
	void givenAFilteredPage_whenReturningFromAnotherPage_thenTheSamePartIsShown(String directory, String part, String link) {
		// given
		setupPage();
		page.navigate(site(directory + ".html"));
		page.locator("#season-filter").selectOption(fixture.later().getId().toString());
		page.locator("#search-input").fill("2096");
		control("Next").click();
		assertThat(status()).hasText(part);

		// when
		page.locator(link).first().click();
		assertThat(page.locator(".overview-table")).hasCount(0);
		page.goBack();

		// then
		assertThat(status()).hasText(part);
		assertThat(page.locator("#search-input")).hasValue("2096");
		assertThat(page.locator("#season-filter")).hasValue(fixture.later().getId().toString());

		// when
		page.reload();

		// then
		assertThat(status()).hasText(part);
	}

	@ParameterizedTest
	@CsvSource({"99, 51 to 61 of 61 drivers", "0, 1 to 25 of 61 drivers", "-2, 1 to 25 of 61 drivers", "abc, 1 to 25 of 61 drivers", "2.5, 1 to 25 of 61 drivers"})
	void givenAPageThatDoesNotExist_whenOpened_thenAValidOneIsShown(String number, String part) {
		// given
		setupPage();

		// when
		page.navigate(site("drivers.html?season=" + fixture.later().getId() + "&page=" + number));

		// then
		assertThat(status()).hasText(part);
	}

	@Test
	void givenAnUnknownSeason_whenOpened_thenAllDriversAreListed() {
		// given
		setupPage();

		// when
		page.navigate(site("drivers.html?season=unknown"));

		// then
		assertThat(page.locator("#season-filter")).hasValue("");
		assertThat(rows()).hasCount(25);
	}

	@Test
	void givenThePrivatePreview_whenPaging_thenItWorksWithoutChangingTheAddress() {
		// given
		setupPage();
		page.navigate(url("/admin/site-preview/" + snapshot + "/drivers.html"));

		// when
		control("Next").click();
		page.evaluate("window.dispatchEvent(new Event('pageshow'))");

		// then
		assertThat(status()).hasText(Pattern.compile("26 to 50 of \\d+ drivers"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"drivers", "teams"})
	void givenNoJavaScript_whenOpened_thenEveryRowIsVisibleAndNoControl(String directory) {
		try (var visitor = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
			// given
			page = visitor.newPage();

			// when
			page.navigate(site(directory + ".html"));

			// then
			assertThat(page.locator(".overview-row:visible")).hasCount(page.locator(".overview-row").count());
			assertThat(page.locator(".overview-row").count()).isGreaterThan(25);
			assertThat(page.locator(".directory-tools")).isHidden();
			assertThat(pager()).isHidden();
		}
	}

	@ParameterizedTest
	@CsvSource({"drivers, 1440", "drivers, 390", "teams, 1440", "teams, 390"})
	void givenDesktopOrPhone_whenPaging_thenTheListFitsAndControlsAreLargeEnough(String directory, int width) {
		// given
		setupPage();
		page.setViewportSize(width, 900);
		page.navigate(site(directory + ".html"));

		// when / then
		requireUsable(directory + "-page-1", width);
		control("Next").click();
		requireUsable(directory + "-page-2", width);
		page.locator("#season-filter").selectOption(fixture.later().getId().toString());
		requireUsable(directory + "-filtered", width);
	}

	private void requireUsable(String name, int width) {
		assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth <= innerWidth")).as("no overflow of " + name).isTrue();
		assertThat((Boolean) page.evaluate("""
				Array.from(document.querySelectorAll('.directory-pager button, .overview-row:not([hidden]) a'))
					.every(control => control.getBoundingClientRect().height >= 44 && control.getBoundingClientRect().width >= 44)""")).as("touch targets of " + name).isTrue();
		var label = rows().first().locator(".directory-figure-label").first();
		if (width == 390) assertThat(label).isVisible();
		else assertThat(label).isHidden();
		page.screenshot(new Page.ScreenshotOptions().setPath(EVIDENCE.resolve(name + "-" + width + ".png")).setFullPage(true));
	}

	private Locator status() {
		return page.locator("#directory-count");
	}

	private Locator rows() {
		return page.locator(".overview-row:visible");
	}

	private Locator pager() {
		return page.locator(".directory-pager").first();
	}

	private Locator control(String name) {
		return pager().getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
	}

	private String site(String name) {
		return url("/public-directories/" + name);
	}

	@TestConfiguration
	static class PublicFiles implements WebMvcConfigurer {
		@Override
		public void addResourceHandlers(ResourceHandlerRegistry registry) {
			registry.addResourceHandler("/public-directories/**").addResourceLocations(ROOT.toUri().toString() + "/", ROOT.toUri().toString());
		}
	}
}
