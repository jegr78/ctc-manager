package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class SiteShareTest {

	@TempDir
	Path root;

	private SpringTemplateEngine engine;

	@BeforeEach
	void prepare() {
		var resolver = new ClassLoaderTemplateResolver();
		resolver.setPrefix("templates/");
		resolver.setSuffix(".html");
		engine = new SpringTemplateEngine();
		engine.setTemplateResolver(resolver);
	}

	@Test
	void givenBaseUrlWithoutSlash_whenBuilt_thenPageAndImageUrlsAreAbsolute() {
		// when
		var share = SiteShare.of("https://example.org/ctc", root, root.resolve("season/test-2027/standings.html"));

		// then
		assertThat(share.pageUrl()).isEqualTo("https://example.org/ctc/season/test-2027/standings.html");
		assertThat(share.imageUrl()).isEqualTo("https://example.org/ctc/assets/img/ctc-share.png");
	}

	@Test
	void givenNoBaseUrl_whenBuilt_thenNoShare() {
		// when / then
		var blank = new SiteProperties();
		blank.setPublicBaseUrl(" ");
		assertThat(SiteShare.of(blank.publicRoot(), root, root.resolve("index.html"))).as("blank base URL").isNull();
		assertThat(SiteShare.of(null, root, root.resolve("index.html"))).as("missing base URL").isNull();
	}

	@Test
	void givenPublicBaseUrl_whenPageWritten_thenPreviewTagsAndShareLinksPointToThePage() throws Exception {
		// given
		String page = "https://example.org/ctc/season/test-2027/links.html";

		// when
		var doc = render("https://example.org/ctc/", "season/test-2027/links.html");

		// then
		assertThat(meta(doc, "property", "og:url")).isEqualTo(page);
		assertThat(meta(doc, "property", "og:image")).isEqualTo("https://example.org/ctc/assets/img/ctc-share.png");
		assertThat(meta(doc, "property", "og:title")).isEqualTo("CTC - Links");
		assertThat(meta(doc, "name", "twitter:card")).isEqualTo("summary_large_image");
		var links = doc.select(".share-bar a");
		assertThat(links.eachText()).containsExactly("X", "Facebook", "WhatsApp", "Reddit", "Bluesky");
		assertThat(links.eachAttr("href")).containsExactly(
				"https://x.com/intent/post?url=https://example.org/ctc/season/test-2027/links.html&text=CTC%20-%20Links",
				"https://www.facebook.com/sharer/sharer.php?u=https://example.org/ctc/season/test-2027/links.html",
				"https://wa.me/?text=CTC%20-%20Links%20https://example.org/ctc/season/test-2027/links.html",
				"https://www.reddit.com/submit?url=https://example.org/ctc/season/test-2027/links.html&title=CTC%20-%20Links",
				"https://bsky.app/intent/compose?text=CTC%20-%20Links%20https://example.org/ctc/season/test-2027/links.html");
		assertThat(links).allSatisfy(link -> {
			assertThat(link.attr("target")).as("new tab").isEqualTo("_blank");
			assertThat(link.attr("rel")).as("no opener or referrer").isEqualTo("noopener noreferrer");
			assertThat(link.attr("aria-label")).as("accessible name").startsWith("Share on " + link.text());
			assertDecorated(link);
		});
		var buttons = doc.select(".share-bar button");
		assertThat(buttons.eachText()).containsExactly("Share", "Copy link");
		assertThat(buttons).allSatisfy(button -> {
			assertThat(button.hasAttr("hidden")).as("revealed only by script").isTrue();
			assertThat(button.attr("data-share-url")).isEqualTo(page);
			assertThat(button.attr("type")).isEqualTo("button");
			assertDecorated(button);
		});
		assertThat(doc.select("script[src$='js/share.js']")).as("share script").hasSize(1);
	}

	@Test
	void givenNoPublicBaseUrl_whenPageWritten_thenNeitherPreviewTagsNorShareBar() throws Exception {
		// when
		var doc = render(null, "links.html");

		// then
		assertThat(doc.select("meta[property^=og:], meta[name^=twitter:]")).as("preview tags").isEmpty();
		assertThat(doc.select(".share-bar")).as("share bar").isEmpty();
		assertThat(doc.select("script[src$='js/share.js']")).as("share script").isEmpty();
	}

	@Test
	void givenLinks_whenWritten_thenTheHostChoosesTheIconAndTheNameStaysText() throws Exception {
		// when
		var doc = render(null, "links.html", link("Channel", "https://youtube.com/@test"), link("Chat", "https://discord.gg/test"),
				link("Lookalike", "https://notyoutube.com/x"), link("Broken", "not a url"));

		// then
		var cards = doc.select(".link-card-target");
		assertThat(cards.select("svg[data-icon]").eachAttr("data-icon")).containsExactly("youtube", "discord", "external", "external");
		assertThat(cards.select(".link-card-name").eachText()).containsExactly("Channel", "Chat", "Lookalike", "Broken");
		assertThat(cards).allSatisfy(SiteShareTest::assertDecorated);
	}

	@Test
	void givenAnyPage_whenWritten_thenMenuListsLinksAndGeneralControlsCarryIcons() throws Exception {
		// when
		var doc = render(null, "links.html");

		// then
		assertThat(doc.select(".nav-links a").last().text()).isEqualTo("Links");
		assertThat(doc.select(".nav-links a[aria-current=page]").text()).isEqualTo("Links");
		assertDecorated(doc.selectFirst(".site-menu > summary"));
		assertThat(doc.selectFirst(".site-menu > summary").text()).isEqualTo("Menu");
		assertDecorated(doc.selectFirst(".footer a[href*=youtube]"));
	}

	private static void assertDecorated(org.jsoup.nodes.Element control) {
		assertThat(control.select("svg")).as("icon of " + control.text()).isNotEmpty().allSatisfy(icon -> {
			assertThat(icon.attr("aria-hidden")).isEqualTo("true");
			assertThat(icon.attr("focusable")).isEqualTo("false");
			assertThat(icon.select("path, circle, rect, title").not("title")).as("inline shape").isNotEmpty();
			assertThat(icon.select("title, use")).isEmpty();
		});
		assertThat(control.text()).as("visible text").isNotBlank();
	}

	private static SiteProperties.LinkEntry link(String name, String url) {
		var link = new SiteProperties.LinkEntry();
		link.setName(name);
		link.setUrl(url);
		return link;
	}

	private Document render(String baseUrl, String file, SiteProperties.LinkEntry... links) throws Exception {
		var properties = new SiteProperties();
		properties.setPublicBaseUrl(baseUrl);
		var writer = new TemplateWriter(engine, null, properties, null);
		var context = new Context(Locale.ENGLISH);
		context.setVariable("currentPage", "links");
		context.setVariable("breadcrumbCurrent", "Links");
		context.setVariable("links", List.of(links));
		var out = root.resolve(file);
		Files.createDirectories(out.getParent());
		writer.write("site/links", context, out, root, "", "");
		return Jsoup.parse(Files.readString(out));
	}

	private static String meta(Document doc, String attribute, String name) {
		return doc.select("meta[" + attribute + "=" + name + "]").attr("content");
	}
}
