package org.ctc.sitegen;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.ctc.testsupport.LocalWireMock;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

@CtcDevSpringBootContext
@Tag("integration")
class HomeNextEventIT {

    private static final String FEED = "/basic.ics";
    private static final String SCRIPTS = "script[src*=local-times.js], script[src*=calendar-events.js], script[src*=next-event.js]";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    @RegisterExtension
    static WireMockExtension wm = LocalWireMock.server();

    @Autowired private SiteGeneratorService generator;
    @Autowired private SiteProperties properties;

    @TempDir Path out;

    private String outputDir;
    private String channel;
    private String icsUrl;
    private boolean enabled;

    @BeforeEach
    void setUp() {
        outputDir = properties.getOutputDir();
        channel = properties.getYoutubeChannelUrl();
        icsUrl = properties.getCalendar().getIcsUrl();
        enabled = properties.getCalendar().isEnabled();
        properties.setOutputDir(out.resolve("site").toString());
        properties.setYoutubeChannelUrl("");
        properties.getCalendar().setIcsUrl(wm.baseUrl() + FEED);
        properties.getCalendar().setEnabled(true);
    }

    @AfterEach
    void tearDown() {
        properties.setOutputDir(outputDir);
        properties.setYoutubeChannelUrl(channel);
        properties.getCalendar().setEnabled(enabled);
        properties.getCalendar().setIcsUrl(icsUrl);
    }

    @Test
    void givenUpcomingEvents_whenGenerating_thenBothPagesComeFromOneDownloadAndHomeShowsOnlyTheNextOne() throws IOException {
        // given
        feed(event("past", "Test Past", -3), event("later", "Test Later", 20), event("next", "Test <b>Next</b>", 10));

        // when
        var warnings = generate();

        // then
        wm.verify(1, getRequestedFor(urlPathEqualTo(FEED)));
        assertThat(warnings).isEmpty();
        var home = page("index.html");
        var section = home.select("section[aria-label=Next event]");
        assertThat(section.hasAttr("hidden")).as("strip hidden").isFalse();
        assertThat(section.first().previousElementSibling().hasClass("landing-hero")).as("directly below the hero").isTrue();
        var strip = section.select("a.home-next");
        assertThat(strip.attr("href")).isEqualTo("./calendar.html");
        assertThat(strip.select(".home-next-title").text()).as("title is escaped").isEqualTo("Test <b>Next</b>");
        assertThat(strip.select("time").text()).as("time without JavaScript").endsWith(" UTC");
        assertThat(strip.select("#next-event-countdown").hasAttr("hidden")).as("countdown needs JavaScript").isTrue();
        assertThat(home.select("template#next-event-list > p").eachText()).containsExactly("Test <b>Next</b>", "Test Later");
        assertThat(home.select(SCRIPTS)).as("scripts").hasSize(3);
        home.select("template").remove();
        assertThat(home.body().text()).as("visible text").containsOnlyOnce("Test <b>Next</b>").doesNotContain("Test Later", "Test Past");
        assertThat(page("calendar.html").select(".calendar-event-title").eachText()).contains("Test <b>Next</b>", "Test Later");
    }

    @Test
    void givenAnUnavailableFeed_whenGenerating_thenHomeHasNoStripAndTheWarningAppearsOnce() throws IOException {
        // given
        wm.stubFor(get(urlPathEqualTo(FEED)).willReturn(aResponse().withStatus(503)));

        // when
        var warnings = generate();

        // then
        wm.verify(1, getRequestedFor(urlPathEqualTo(FEED)));
        assertThat(warnings).containsExactly("Calendar feed unavailable: feed download failed (HTTP 503)");
        assertNoStrip();
        assertThat(page("calendar.html").select("#calendar-unavailable")).hasSize(1);
    }

    @Test
    void givenTheCalendarDisabled_whenGenerating_thenNothingIsDownloadedAndHomeHasNoStrip() throws IOException {
        // given
        properties.getCalendar().setEnabled(false);

        // when
        var warnings = generate();

        // then
        wm.verify(0, getRequestedFor(urlPathEqualTo(FEED)));
        assertThat(warnings).isEmpty();
        assertNoStrip();
        assertThat(out.resolve("site/calendar.html")).doesNotExist();
    }

    @Test
    void givenOnlyEndedEvents_whenGenerating_thenHomeHasNoStrip() throws IOException {
        // given
        feed(event("past", "Test Past", -3));

        // when
        var warnings = generate();

        // then
        assertThat(warnings).isEmpty();
        assertNoStrip();
        assertThat(page("calendar.html").select(".calendar-event-title").eachText()).as("still on the calendar page").contains("Test Past");
    }

    private void assertNoStrip() throws IOException {
        assertThat(page("index.html").select("[class^=home-next], [id^=next-event], [aria-label=Next event], " + SCRIPTS)).as("traces of the strip").isEmpty();
    }

    private List<String> generate() {
        var result = generator.generate();
        assertThat(result.getErrors()).isEmpty();
        return result.getWarnings().stream().filter(warning -> warning.startsWith("Calendar")).toList();
    }

    private Document page(String name) throws IOException {
        return Jsoup.parse(Files.readString(out.resolve("site").resolve(name)));
    }

    private static void feed(String... events) {
        wm.stubFor(get(urlPathEqualTo(FEED)).willReturn(aResponse().withStatus(200).withBody(
                "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Test//EN\r\n" + String.join("", events) + "END:VCALENDAR\r\n")));
    }

    private static String event(String uid, String title, int inDays) {
        var start = Instant.now().plus(inDays, ChronoUnit.DAYS);
        return "BEGIN:VEVENT\r\nUID:" + uid + "@test\r\nDTSTAMP:" + STAMP.format(start) + "\r\nDTSTART:" + STAMP.format(start)
                + "\r\nDTEND:" + STAMP.format(start.plus(90, ChronoUnit.MINUTES)) + "\r\nSUMMARY:" + title + "\r\nEND:VEVENT\r\n";
    }
}
