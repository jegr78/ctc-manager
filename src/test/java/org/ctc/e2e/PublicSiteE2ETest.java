package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.testsupport.PublicSiteFixture;
import org.ctc.testsupport.SitegenTestDir;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Opens a generated site the way visitors do, and its snapshot the way the private preview serves it. */
@Tag("e2e")
@Import(PublicSiteE2ETest.PublicFiles.class)
class PublicSiteE2ETest extends PlaywrightConfig {

	private static final Path PARENT = SitegenTestDir.create("public-site");
	private static final Path ROOT = PARENT.resolve("site");
	private static final Path EVIDENCE = Path.of("target/failsafe-reports/public-site");
	private static final String VIDEO = "dQw4w9WgXcQ";

	@Autowired private SiteGeneratorService generator;
	@Autowired private SiteProperties properties;
	@Autowired private PublicSiteFixture fixtures;

	private PublicSiteFixture.Fixture fixture;
	private SiteGeneratorService.GenerationResult result;
	private String outputDir;
	private String uploadDir;
	private String channel;
	private String video;
	private boolean includeTestSeasons;

	@BeforeEach
	void generate() throws IOException {
		outputDir = properties.getOutputDir();
		uploadDir = (String) ReflectionTestUtils.getField(generator, "uploadDir");
		channel = properties.getYoutubeChannelUrl();
		video = properties.getYoutubeVideoId();
		includeTestSeasons = properties.isIncludeTestSeasons();
		darkLogo(PARENT.resolve("uploads/teams/test/logo.png"));
		properties.setOutputDir(ROOT.toString());
		properties.setPublicBaseUrl(url("/public-site"));
		properties.setYoutubeChannelUrl("");
		properties.setYoutubeVideoId(VIDEO);
		properties.setIncludeTestSeasons(true);
		generator.setUploadDir(PARENT.resolve("uploads").toString());
		fixture = fixtures.create("/uploads/teams/test/logo.png");
		result = generator.generate();
		assertThat(result.getErrors()).isEmpty();
		Files.createDirectories(EVIDENCE);
	}

	@AfterEach
	void restore() {
		teardownPage();
		properties.setOutputDir(outputDir);
		properties.setPublicBaseUrl(null);
		properties.setYoutubeChannelUrl(channel);
		properties.setYoutubeVideoId(video);
		properties.setIncludeTestSeasons(includeTestSeasons);
		generator.setUploadDir(uploadDir);
		fixtures.delete(fixture);
	}

	@Test
	void givenVisitorInTokyo_whenReadingRaceStarts_thenDatesAndTimesAreLocal() {
		try (var visitor = browser.newContext(new Browser.NewContextOptions().setTimezoneId("Asia/Tokyo").setLocale("en-GB"))) {
			// given
			page = visitor.newPage();

			// when
			page.navigate(site(season("matchday/" + fixture.matchdayOne() + ".html")));

			// then
			assertThat(page.locator("[data-timezone-note]")).hasText("Times in Asia/Tokyo (your timezone)");
			assertThat(page.locator(".race-start time").first()).containsText("8 Mar 2098");
			assertThat(page.locator(".race-start time").first()).containsText("05:00");
			page.navigate(site(season("matchdays.html")));
			assertThat(page.locator(".matchday-link-date").first()).hasText(Pattern.compile("8 Mar 2098 – .*9 Mar 2098"));
			page.navigate(site(season("playoff.html")));
			page.locator(".playoff-legs summary").first().click();
			assertThat(page.locator(".leg-start").first()).containsText("04:00");
		}
	}

	@Test
	void givenNoJavaScript_whenReadingRaceStarts_thenTheyShowInUtc() {
		try (var visitor = browser.newContext(new Browser.NewContextOptions().setTimezoneId("Asia/Tokyo").setJavaScriptEnabled(false))) {
			// given
			page = visitor.newPage();

			// when
			page.navigate(site(season("matchday/" + fixture.matchdayOne() + ".html")));

			// then
			assertThat(page.locator(".race-start time").first()).hasText("Fri 7 Mar 2098, 20:00 UTC");
			assertThat(page.locator("[data-timezone-note]")).hasText("Times are shown in UTC.");
			page.navigate(site("index.html"));
			assertThat(page.locator(".landing-trailer-link")).hasAttribute("href", "https://www.youtube.com/watch?v=" + VIDEO);
		}
	}

	@Test
	void givenAnyPage_whenOpened_thenOnlyTheHomePageRequestsYouTube() throws IOException {
		// given
		setupPage();
		var external = new ArrayList<String>();
		page.route(Pattern.compile("^https?://(?!localhost).*"), Route::abort);
		page.onRequest(request -> {
			if (!request.url().startsWith(url("/")) && !request.url().startsWith("data:")) external.add(request.url());
		});
		var seasonDirectory = ROOT.resolve(season(""));

		// when
		List<String> pages;
		try (var files = Files.walk(ROOT)) {
			pages = files.filter(file -> file.toString().endsWith(".html"))
					.filter(file -> file.getParent().equals(ROOT) || file.startsWith(seasonDirectory) || file.toString().contains(fixture.first().getId().toString()))
					.map(file -> ROOT.relativize(file).toString()).filter(name -> !name.equals("index.html")).toList();
		}
		assertThat(pages).hasSizeGreaterThan(20);
		for (var name : pages) page.navigate(site(name));

		// then
		assertThat(external).isEmpty();
		page.navigate(site("index.html"));
		page.waitForCondition(() -> !external.isEmpty());
		assertThat(external).singleElement().asString().as("the embed without cookies").startsWith("https://www.youtube-nocookie.com/embed/" + VIDEO + "?autoplay=1&mute=1");

		// when
		external.clear();
		page.emulateMedia(new Page.EmulateMediaOptions().setReducedMotion(com.microsoft.playwright.options.ReducedMotion.REDUCE));
		page.reload();

		// then
		assertThat(page.locator(".hero-video-bg iframe")).hasCount(0);
		assertThat(external).as("visitors who want less motion").isEmpty();

		// when
		page.emulateMedia(new Page.EmulateMediaOptions().setReducedMotion(com.microsoft.playwright.options.ReducedMotion.NO_PREFERENCE));
		page.addInitScript("Object.defineProperty(navigator, 'connection', {value: {saveData: true}})");
		page.reload();

		// then
		assertThat(page.locator(".hero-video-bg iframe")).hasCount(0);
		assertThat(external).as("visitors who save data").isEmpty();
	}

	@ParameterizedTest
	@org.junit.jupiter.params.provider.CsvSource({"teams.html, directory.js, .overview-table", "drivers.html, directory.js, .overview-table", "archive.html, archive.js, .archive-full-table"})
	void givenAListWithFilters_whenItsScriptIsStillMissing_thenTheListWaitsForTheFilterBar(String file, String script, String list) {
		// given
		setupPage();
		var held = new ArrayList<Route>();
		page.route("**/" + script + "*", held::add);

		// when
		page.navigate(site(file), new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.COMMIT));

		// then
		assertThat(page.locator(list)).hasCSS("visibility", "hidden");

		// when
		page.waitForCondition(() -> !held.isEmpty());
		held.getFirst().resume();

		// then
		assertThat(page.locator(".directory-tools, .archive-tools")).isVisible();
		assertThat(page.locator(list)).hasCSS("visibility", "visible");
	}

	@Test
	void givenDriverWithRaces_whenOpeningTheSeasonPage_thenTheMatchdayLinksOfTheTableAreLargeEnoughToHit() throws IOException {
		// given
		setupPage();
		page.setViewportSize(1440, 900);
		String driver;
		try (var files = Files.list(ROOT.resolve(season("driver")))) {
			driver = files.filter(file -> contains(file, "history-full-table")).findFirst().orElseThrow().getFileName().toString();
		}

		// when
		page.navigate(site(season("driver/" + driver)));

		// then
		var link = page.locator(".history-full-table td .entity-link").first();
		assertThat(link).isVisible();
		assertThat(link.boundingBox().height).as("height of a click target").isGreaterThanOrEqualTo(24);
	}

	private static boolean contains(Path file, String text) {
		try {
			return Files.readString(file).contains(text);
		} catch (IOException unreadable) {
			throw new java.io.UncheckedIOException(unreadable);
		}
	}

	@Test
	void givenAPlayerThatIsNotPlayingYet_whenItReportsThatItPlays_thenTheTrailerFadesIn() {
		// given
		setupPage();
		page.route("https://www.youtube-nocookie.com/**", route -> route.fulfill(new Route.FulfillOptions().setContentType("text/html").setBody("""
				<script>
				let state = 3, asked = 0;
				addEventListener('message', question => {
				    asked++;
				    question.source.postMessage(JSON.stringify({event: 'infoDelivery', info: {playerState: state}}), '*');
				});
				</script>""")));
		page.clock().install();
		page.navigate(site("index.html"));
		var background = page.locator(".hero-video-bg");
		assertThat(background.locator("iframe")).hasCount(1);
		page.waitForCondition(() -> {
			page.clock().runFor(5_000);
			return (Integer) page.frames().getLast().evaluate("asked") > 5;
		});
		assertThat(background).not().hasClass(Pattern.compile("is-playing"));

		// when
		page.frames().getLast().evaluate("state = 1");

		// then
		page.waitForCondition(() -> {
			page.clock().runFor(1_000);
			return background.getAttribute("class").contains("is-playing");
		});
	}

	@Test
	void givenAnUnknownDeepAddress_whenGitHubPagesAnswersWithTheMissingPage_thenItIsStyledAndLeadsHome() throws IOException {
		// given
		setupPage();
		var body = Files.readString(ROOT.resolve("404.html"));
		page.route("**/no/such/page.html", route -> route.fulfill(new Route.FulfillOptions().setStatus(404).setContentType("text/html").setBody(body)));

		// when
		page.navigate(site("no/such/page.html"));

		// then
		assertThat(page.locator("h1")).hasText("Page not found");
		assertThat(page.locator(".button-link").first()).hasCSS("display", "inline-flex");
		page.locator(".button-link").first().click();
		assertThat(page).hasURL(site("index.html"));
	}

	@Test
	void givenThePreviewPolicy_whenTheTrailerIsBlocked_thenAHintTakesItsPlaceAndServedPagesNeverShowIt() {
		// given
		setupPage();
		page.route("https://www.youtube-nocookie.com/**", Route::abort);

		// when / then
		page.navigate(site("index.html"));
		page.waitForTimeout(500);
		assertThat(page.locator("#trailer-hint")).isHidden();
		page.navigate(url("/admin/site-preview/" + result.getSnapshot().id() + "/index.html"));
		assertThat(page.locator("#trailer-hint")).isVisible();
		assertThat(page.locator("#trailer-hint")).hasText("Channel trailer plays here on the public website");
		assertThat(page.locator(".landing-actions .icon").first()).isVisible();
		for (int width : new int[]{1440, 390}) shoot("home-preview", width);
	}

	@Test
	void givenTheShareBar_whenCopyingTheLink_thenTheCheckIconAndTheMessageConfirmIt() {
		// given
		context = browser.newContext(new Browser.NewContextOptions().setPermissions(List.of("clipboard-read", "clipboard-write")));
		page = context.newPage();
		page.navigate(site("links.html"));
		var copy = page.locator(".share-copy");
		assertThat(copy.locator("[data-icon=link]")).isVisible();

		// when
		copy.click();

		// then
		assertThat(page.locator(".share-status")).hasText("Link copied.");
		assertThat(copy.locator("[data-icon=check]")).isVisible();
		assertThat(copy.locator("[data-icon=link]")).isHidden();
		assertThat(copy).hasText("Copy link");
		assertThat(copy.locator("[data-icon=link]")).isVisible();
	}

	@ParameterizedTest
	@ValueSource(ints = {1440, 390})
	void givenDesktopOrPhone_whenBrowsingTheSite_thenNothingOverflowsAndControlsStayUsable(int width) {
		// given
		setupPage();
		page.route("https://www.youtube-nocookie.com/**", Route::abort);
		var pages = new java.util.LinkedHashMap<String, String>();
		pages.put("home", "index.html");
		pages.put("matchdays", season("matchdays.html"));
		pages.put("matchday", season("matchday/" + fixture.matchdayOne() + ".html"));
		pages.put("playoff-race", season("matchday/" + fixture.semifinalDayOne() + ".html"));
		pages.put("bracket", season("playoff.html"));
		pages.put("standings", season("standings.html"));
		pages.put("alltime-standings", "alltime-standings.html");
		pages.put("teams", "teams.html");
		pages.put("team", season("team/" + fixture.alpha().getId() + ".html"));
		pages.put("team-career", "team/" + fixture.alpha().getId() + ".html");
		pages.put("archive", "archive.html");
		pages.put("links", "links.html");
		pages.put("404", "404.html");

		for (var entry : pages.entrySet()) {
			// when
			page.setViewportSize(width, 900);
			assertThat(page.navigate(site(entry.getValue())).status()).as(entry.getValue()).isEqualTo(200);
			page.evaluate("document.querySelectorAll('.playoff-legs').forEach(legs => legs.open = true)");

			// then
			assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth <= innerWidth")).as("overflow of " + entry.getKey()).isTrue();
			assertThat((Boolean) page.evaluate("""
					Array.from(document.querySelectorAll('.share-links a, .share-links button:not([hidden]), .button-link, .landing-actions a, .site-menu > summary'))
						.every(control => control.getBoundingClientRect().height >= 44)""")).as("touch height on " + entry.getKey()).isTrue();
			shoot(entry.getKey(), width);
		}
	}

	@Test
	void givenTeamDirectory_whenShownOnADesktop_thenTheCellsOfARowEndOnOneLine() {
		// given
		setupPage();
		page.setViewportSize(1440, 900);

		// when
		page.navigate(site("teams.html"));

		// then
		assertThat((Boolean) page.evaluate("""
				Array.from(document.querySelectorAll('.overview-row')).every(row =>
					Math.abs(row.cells[0].getBoundingClientRect().bottom - row.cells[1].getBoundingClientRect().bottom) < 0.5)""")).isTrue();
	}

	@Test
	void givenAMatchThatWasNotPlayed_whenOpeningTheAdminBracket_thenItsMarkerAlignsWithTheTeamNames() {
		// given
		setupPage();

		// when
		page.navigate(url("/admin/playoffs/" + fixture.playoffId()));

		// then
		var match = page.locator(".bracket-matchup", new Page.LocatorOptions().setHas(page.locator(".bracket-status")));
		assertThat(match.locator(".bracket-status")).hasText("Not played");
		assertThat(match.locator(".bracket-status")).hasCSS("padding-left", "14px");
		assertThat(match.locator(".bracket-team").first()).hasCSS("padding-left", "14px");
		for (int width : new int[]{1440, 390}) {
			page.setViewportSize(width, 900);
			page.reload();
			shoot("admin-bracket", width);
		}
	}

	private void shoot(String name, int width) {
		page.setViewportSize(width, 900);
		page.screenshot(new Page.ScreenshotOptions().setPath(EVIDENCE.resolve(name + "-" + width + ".png")).setFullPage(true));
	}

	private String season(String name) {
		return "season/" + fixture.season().getId() + "/" + name;
	}

	private String site(String name) {
		return url("/public-site/" + name);
	}

	private static void darkLogo(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		var image = new BufferedImage(128, 96, BufferedImage.TYPE_INT_ARGB);
		var graphics = image.createGraphics();
		graphics.setColor(new Color(20, 20, 20));
		graphics.setStroke(new BasicStroke(12));
		graphics.drawOval(16, 8, 80, 80);
		graphics.drawLine(56, 48, 120, 48);
		graphics.dispose();
		ImageIO.write(image, "png", file.toFile());
	}

	@TestConfiguration
	static class PublicFiles implements WebMvcConfigurer {
		@Override
		public void addResourceHandlers(ResourceHandlerRegistry registry) {
			registry.addResourceHandler("/public-site/**").addResourceLocations(ROOT.toUri().toString() + "/", ROOT.toUri().toString());
		}
	}
}
