package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.ctc.domain.model.Season;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class TemplateWriterTest {

	@TempDir
	Path root;

	@Test
	void givenOutputFileOutsideTheSiteRoot_whenWritten_thenRefusedWithoutRendering() {
		// given
		TemplateEngine engine = mock(TemplateEngine.class);
		var writer = new TemplateWriter(engine);
		Path outside = root.resolve("season/s/team/../../../../evil.html");

		// when / then
		assertThatThrownBy(() -> writer.write("site/team-profile", new Context(Locale.ENGLISH), outside, root, "", ""))
				.isInstanceOf(IOException.class)
				.hasMessageStartingWith("Refusing to write outside the site output");
		verifyNoInteractions(engine);
		assertThat(root.getParent().resolve("evil.html")).as("file outside the root").doesNotExist();
	}

	@Test
	void givenActiveCalendar_whenWritingPage_thenNavigationLinksCalendar() throws Exception {
		// given
		var properties = calendarProperties(true);

		// when
		var page = writeLinksPage(properties, "season/s1/links.html");

		// then
		var link = page.select("nav.nav a:matchesOwn(^Calendar$)");
		assertThat(link).as("calendar navigation link").hasSize(1);
		assertThat(link.attr("href")).isEqualTo("../../calendar.html");
		assertThat(link.hasAttr("aria-current")).as("calendar marked current on another page").isFalse();
	}

	@Test
	void givenInactiveCalendar_whenWritingPage_thenNoCalendarLink() throws Exception {
		// given
		var properties = calendarProperties(false);

		// when
		var page = writeLinksPage(properties, "links.html");

		// then
		assertThat(page.select("a[href$=calendar.html]")).as("calendar links").isEmpty();
	}

	@Test
	void givenNoProperties_whenWritingPage_thenNoCalendarLink() throws Exception {
		// when
		var page = writeLinksPage(null, "links.html");

		// then
		assertThat(page.select("a[href$=calendar.html]")).as("calendar links without site properties").isEmpty();
	}

	@Test
	void givenCalendarPage_whenWriting_thenCalendarLinkIsCurrent() throws Exception {
		// given
		var properties = calendarProperties(true);
		var context = new Context(Locale.ENGLISH);
		context.setVariable("currentPage", "calendar");
		context.setVariable("links", List.of());

		// when
		var page = write(properties, context, "links.html");

		// then
		var current = page.select("nav.nav a[aria-current=page]");
		assertThat(current.text()).as("current navigation entry").isEqualTo("Calendar");
		assertThat(current.attr("href")).isEqualTo("./calendar.html");
	}

	@Test
	void givenVideoIdOrNone_whenWritingTheHomePage_thenTheTrailerLinkFollowsIt() throws Exception {
		// given
		var with = new Context(Locale.ENGLISH);
		with.setVariable("videoId", "dQw4w9WgXcQ");

		// when
		var page = write("site/index", null, with, "with.html");
		var plain = write("site/index", null, new Context(Locale.ENGLISH), "without.html");

		// then
		var link = page.selectFirst(".landing-actions a[href*=youtube]");
		assertThat(link.attr("href")).isEqualTo("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
		assertThat(link.attr("target")).isEqualTo("_blank");
		assertThat(link.attr("rel")).isEqualTo("noopener");
		assertThat(link.text()).isEqualTo("Watch trailer (opens in a new tab)");
		assertThat(link.select("svg[data-icon=youtube]")).hasSize(1);
		assertThat(page.selectFirst("#trailer-hint").hasAttr("hidden")).as("hint without a blocked player").isTrue();
		assertThat(plain.select(".landing-actions a[href*=youtube], #trailer-hint")).as("without a video").isEmpty();
	}

	@Test
	void givenPublicAddressOfTheApplicationOrNone_whenWritingAPage_thenTheMenuLinksTheSignupFormOnlyWithIt() throws Exception {
		// when
		var with = signupMenu("https://app.example.test");
		var without = signupMenu("");
		var unusable = signupMenu("app.example.test");

		// then
		assertThat(with.select(".nav-links a[href='./signup.html']").text()).isEqualTo("Team signup");
		assertThat(without.select("a[href*=signup]")).isEmpty();
		assertThat(unusable.select("a[href*=signup]")).isEmpty();
	}

	@Test
	void givenEveryPageTemplate_whenDescribingIt_thenItHasItsOwnShortSentence() throws Exception {
		// given
		List<String> templates;
		try (var files = Files.list(Path.of("src/main/resources/templates/site"))) {
			templates = files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(".html"))
					.filter(name -> !List.of("layout.html", "redirect.html", "not-found.html").contains(name))
					.map(name -> "site/" + name.replace(".html", "")).toList();
		}

		// when
		var descriptions = templates.stream().map(SiteDescriptions::of).toList();
		var properties = new SiteProperties();
		properties.setPublicBaseUrl("https://example.org/cup");
		var page = writeLinksPage(properties, "links.html");
		var home = home("", false, homeContext());

		// then
		assertThat(descriptions).doesNotHaveDuplicates().allMatch(text -> text.length() <= 120);
		assertThat(page.select("meta[name=description]").attr("content")).isEqualTo("Links: " + SiteDescriptions.of("site/links"));
		assertThat(page.select("meta[property=og:description]").attr("content")).as("shared links").isEqualTo("Links: " + SiteDescriptions.of("site/links"));
		assertThat(home.select("meta[name=description]").attr("content")).isEqualTo(SiteDescriptions.HOME);
	}

	private static Context homeContext() {
		var context = new Context(Locale.ENGLISH);
		context.setVariable("currentPage", "home");
		return context;
	}

	@Test
	void givenPagesOfTheMenu_whenWritingTheHomePage_thenEveryOneHasATile() throws Exception {
		// when
		var with = home("https://app.example.test", true, new Context(Locale.ENGLISH));
		var without = home("", false, new Context(Locale.ENGLISH));

		// then
		for (var page : List.of(with, without)) {
			var menu = page.select(".nav-links a").eachAttr("href");
			menu.remove("./index.html");
			assertThat(page.select("#explore-cup a").eachAttr("href")).containsExactlyElementsOf(menu);
		}
		assertThat(with.select("#explore-cup a").eachAttr("href")).contains("./signup.html", "./calendar.html");
	}

	@Test
	void givenOpenSignupsOrNone_whenWritingTheHomePage_thenTheHeaderOffersTheFormOnlyWhileTheyAreOpen() throws Exception {
		// given
		var season = new Season();
		season.setSignupClosesAt(java.time.Instant.parse("2027-01-31T22:00:00Z"));
		var open = new Context(Locale.ENGLISH);
		open.setVariable("openSignup", season);

		// when
		var button = home("https://app.example.test", true, open).selectFirst(".landing-actions #home-signup");
		var closed = home("https://app.example.test", true, new Context(Locale.ENGLISH));
		var noForm = home("", true, open);

		// then
		assertThat(button.text()).isEqualTo("Sign up your team →");
		assertThat(button.attr("href")).isEqualTo("./signup.html");
		assertThat(button.attr("data-closes")).isEqualTo("2027-01-31T22:00:00Z");
		assertThat(closed.select("#home-signup")).isEmpty();
		assertThat(noForm.select("a[href*=signup]")).as("without an address of the application").isEmpty();
	}

	private Document home(String application, boolean calendar, Context context) throws IOException {
		new TemplateWriter(engine(), null, calendarProperties(calendar), new SignupPageProperties(application, null))
				.write("site/index", context, root.resolve("home.html"), root, "", "");
		return Jsoup.parse(Files.readString(root.resolve("home.html")));
	}

	private Document signupMenu(String address) throws IOException {
		var context = new Context(Locale.ENGLISH);
		context.setVariable("currentPage", "links");
		context.setVariable("links", List.of());
		new TemplateWriter(engine(), null, new SiteProperties(), new SignupPageProperties(address, null))
				.write("site/links", context, root.resolve("menu.html"), root, "", "");
		return Jsoup.parse(Files.readString(root.resolve("menu.html")));
	}

	private static SiteProperties calendarProperties(boolean enabled) {
		var properties = new SiteProperties();
		properties.getCalendar().setIcsUrl("https://calendar.example.test/basic.ics");
		properties.getCalendar().setEnabled(enabled);
		return properties;
	}

	private Document writeLinksPage(SiteProperties properties, String file) throws IOException {
		var context = new Context(Locale.ENGLISH);
		context.setVariable("currentPage", "links");
		context.setVariable("links", List.of());
		return write(properties, context, file);
	}

	private Document write(SiteProperties properties, Context context, String file) throws IOException {
		return write("site/links", properties, context, file);
	}

	private static SpringTemplateEngine engine() {
		var resolver = new ClassLoaderTemplateResolver();
		resolver.setPrefix("templates/");
		resolver.setSuffix(".html");
		var engine = new SpringTemplateEngine();
		engine.setTemplateResolver(resolver);
		return engine;
	}

	private Document write(String template, SiteProperties properties, Context context, String file) throws IOException {
		Path out = root.resolve(file);
		Files.createDirectories(out.getParent());
		new TemplateWriter(engine(), null, properties, null).write(template, context, out, root, "", "");
		return Jsoup.parse(Files.readString(out));
	}
}
