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
		var resolver = new ClassLoaderTemplateResolver();
		resolver.setPrefix("templates/");
		resolver.setSuffix(".html");
		var engine = new SpringTemplateEngine();
		engine.setTemplateResolver(resolver);
		Path out = root.resolve(file);
		Files.createDirectories(out.getParent());
		new TemplateWriter(engine, null, properties).write("site/links", context, out, root, "", "");
		return Jsoup.parse(Files.readString(out));
	}
}
