package org.ctc.sitegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.ctc.sitegen.calendar.CalendarFeed;
import org.ctc.sitegen.calendar.CalendarFeedService;
import org.ctc.sitegen.calendar.CalendarOccurrence;
import org.ctc.sitegen.calendar.CalendarRaceLinks;
import org.ctc.sitegen.calendar.RaceLink;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class CalendarPageGeneratorTest {

    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");
    private static final String ICS = "https://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics";
    private static final String GOOGLE = "https://calendar.google.com/calendar/u/0?cid=Y29tbXVuaXR5dGVhbWN1cEBnbWFpbC5jb20";

    @TempDir Path root;

    private final CalendarFeedService feeds = mock(CalendarFeedService.class);
    private final CalendarRaceLinks raceLinks = mock(CalendarRaceLinks.class);
    private final SiteProperties properties = new SiteProperties();
    private CalendarPageGenerator generator;
    private SiteGeneratorService.GenerationResult result;

    @BeforeEach
    void setUp() {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        properties.getCalendar().setIcsUrl(ICS);
        properties.getCalendar().setSubscribeUrl(GOOGLE);
        generator = new CalendarPageGenerator(feeds, raceLinks, properties, new TemplateWriter(engine, null, properties, null),
                Clock.fixed(NOW, ZoneOffset.UTC));
        result = new SiteGeneratorService.GenerationResult();
        when(raceLinks.resolve(any())).thenReturn(List.of());
    }

    @Test
    void givenFeedWithRaceEvent_whenGenerating_thenTitleLinksRacePage() throws Exception {
        // given
        feed(timed("race-1@google.com", "MD1 - GXR vs. DTR", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"));
        when(raceLinks.resolve(any())).thenReturn(List.of(
                new RaceLink("race-1@google.com", "season/s1/matchday/md-1.html", Instant.parse("2027-01-08T20:30:00Z"))));

        // when
        var page = generate();

        // then
        var link = page.select("#calendar-events .calendar-event a.detail-link");
        assertThat(link).as("linked title").hasSize(1);
        assertThat(link.text()).isEqualTo("MD1 - GXR vs. DTR");
        assertThat(link.attr("href")).as("race page relative to the calendar page").endsWith("season/s1/matchday/md-1.html");
        assertThat(result.getWarnings()).as("warnings").isEmpty();
        assertThat(result.getPagesGenerated()).as("pages").isEqualTo(1);
    }

    @Test
    void givenManualEvent_whenGenerating_thenTitleHasNoLink() throws Exception {
        // given
        feed(timed("manual@google.com", "Season launch stream", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"));

        // when
        var page = generate();

        // then
        var event = page.selectFirst("#calendar-events .calendar-event");
        assertThat(event).as("event").isNotNull();
        assertThat(event.select("a")).as("links in a manual event").isEmpty();
        assertThat(event.text()).as("event text").contains("Season launch stream");
    }

    @Test
    void givenTimedAndAllDayEvents_whenGenerating_thenDataAttributesAndUtcTextAreWritten() throws Exception {
        // given
        feed(timed("timed@google.com", "Timed", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"),
                new CalendarOccurrence("day@google.com", null, null, LocalDate.parse("2027-01-09"), LocalDate.parse("2027-01-11"),
                        true, null, "Online", null));

        // when
        var page = generate();

        // then
        var events = page.select("#calendar-events .calendar-event");
        assertThat(events).as("events").hasSize(2);
        var timed = events.get(0);
        assertThat(timed.attr("data-start")).isEqualTo("2027-01-08T20:30:00Z");
        assertThat(timed.attr("data-end")).isEqualTo("2027-01-08T22:00:00Z");
        assertThat(timed.hasAttr("data-all-day")).as("timed event marked all-day").isFalse();
        assertThat(timed.selectFirst("time").attr("datetime")).isEqualTo("2027-01-08T20:30:00Z");
        assertThat(timed.selectFirst("time").text()).isEqualTo("Fri 8 Jan 2027, 20:30 UTC");
        var allDay = events.get(1);
        assertThat(allDay.attr("data-all-day")).isEqualTo("true");
        assertThat(allDay.attr("data-start-date")).isEqualTo("2027-01-09");
        assertThat(allDay.attr("data-end-date")).isEqualTo("2027-01-11");
        assertThat(allDay.hasAttr("data-start")).as("all-day event carries an instant").isFalse();
        assertThat(allDay.selectFirst("time").attr("datetime")).isEqualTo("2027-01-09");
        assertThat(allDay.selectFirst("time").text()).isEqualTo("Sat 9 Jan 2027");
        assertThat(allDay.text()).as("untitled event").contains("Untitled event").contains("Online");
    }

    @Test
    void givenEventsInTwoMonths_whenGenerating_thenGroupedByUtcMonth() throws Exception {
        // given
        feed(timed("a@google.com", "December race", "2026-12-31T23:30:00Z", "2027-01-01T01:00:00Z"),
                timed("b@google.com", "January race", "2027-01-01T00:30:00Z", "2027-01-01T02:00:00Z"),
                timed("c@google.com", "Second January race", "2027-01-15T20:00:00Z", "2027-01-15T21:30:00Z"));

        // when
        var page = generate();

        // then
        var groups = page.select("#calendar-events .calendar-month-group");
        assertThat(groups).extracting(group -> group.selectFirst("h3").text()).as("month labels")
                .containsExactly("December 2026", "January 2027");
        assertThat(groups.get(0).select(".calendar-event")).as("December events").hasSize(1);
        assertThat(groups.get(1).select(".calendar-event")).as("January events").hasSize(2);
    }

    @Test
    void givenScriptDescription_whenGenerating_thenNoScriptElementInPage() throws Exception {
        // given
        feed(new CalendarOccurrence("d@google.com", Instant.parse("2027-01-08T20:30:00Z"), Instant.parse("2027-01-08T22:00:00Z"),
                null, null, false, "Described", null, "<p>Lobby opens <b>early</b></p><script>alert(1)</script>"));

        // when
        var page = generate();

        // then
        assertThat(page.select("script:not([src])")).as("inline scripts").isEmpty();
        assertThat(page.select(".calendar-event script")).as("scripts in events").isEmpty();
        var details = page.selectFirst(".calendar-event details");
        assertThat(details).as("description disclosure").isNotNull();
        assertThat(details.select("b").text()).isEqualTo("early");
    }

    @Test
    void givenEventWithoutDescription_whenGenerating_thenNoDetails() throws Exception {
        // given
        feed(timed("plain@google.com", "Plain", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"));

        // when
        var page = generate();

        // then
        assertThat(page.select(".calendar-event details")).as("details without description").isEmpty();
    }

    @Test
    void givenAvailableFeed_whenGenerating_thenEveryCalendarElementOccursOnceAndScriptIsDeferred() throws Exception {
        // given
        feed(timed("e@google.com", "Event", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"));

        // when
        var page = generate();

        // then
        for (String id : List.of("calendar-timezone", "calendar-next", "calendar-upcoming", "calendar-empty",
                "calendar-month-prev", "calendar-month-title", "calendar-month-next", "calendar-month", "calendar-events",
                "calendar-subscribe", "calendar-google")) {
            assertThat(page.select("[id=" + id + "]")).as("#" + id).hasSize(1);
        }
        assertThat(page.select("#calendar-unavailable")).as("unavailable notice").isEmpty();
        var script = page.selectFirst("script[src$=js/calendar.js]");
        assertThat(script).as("calendar script").isNotNull();
        assertThat(script.attr("src")).isEqualTo("assets/js/calendar.js");
        assertThat(script.hasAttr("defer")).as("deferred").isTrue();
        assertThat(page.text()).as("generation time").contains("Calendar as of 20 Dec 2026, 10:00 UTC");
        assertThat(page.select("nav a[aria-current=page]").text()).as("current navigation entry").isEqualTo("Calendar");
        assertThat(page.select(".breadcrumb-current").text()).as("breadcrumb").isEqualTo("Calendar");
    }

    @Test
    void givenUnavailableFeed_whenGenerating_thenUnavailablePageAndWarning() throws Exception {
        // given
        when(feeds.load(NOW)).thenReturn(CalendarFeed.unavailable("feed download failed (HTTP 404)"));

        // when
        var page = generate();

        // then
        assertThat(page.select("#calendar-unavailable").text()).as("unavailable notice").isEqualTo("Calendar currently unavailable.");
        assertThat(page.select("#calendar-events")).as("event list").isEmpty();
        assertThat(page.select("#calendar-next, #calendar-upcoming, #calendar-month")).as("calendar views").isEmpty();
        assertThat(page.select("#calendar-subscribe")).as("subscribe link").hasSize(1);
        assertThat(page.select("#calendar-google")).as("Google link").hasSize(1);
        assertThat(result.getWarnings()).containsExactly("Calendar feed unavailable: feed download failed (HTTP 404)");
        verifyNoInteractions(raceLinks);
    }

    @Test
    void givenLinkedRaceMissingFromFeed_whenGenerating_thenWarningCountsIt() throws Exception {
        // given
        feed(timed("present@google.com", "Present", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"));
        when(raceLinks.resolve(any())).thenReturn(List.of(
                new RaceLink("present@google.com", "season/s1/matchday/md-1.html", Instant.parse("2027-01-08T20:30:00Z")),
                new RaceLink("missing@google.com", "season/s1/matchday/md-2.html", Instant.parse("2027-01-15T20:30:00Z")),
                new RaceLink("old@google.com", "season/s0/matchday/md-1.html", Instant.parse("2025-03-01T20:30:00Z")),
                new RaceLink("unscheduled@google.com", "season/s1/matchday/md-3.html", null)));

        // when
        generate();

        // then
        assertThat(result.getWarnings()).containsExactly("1 races with a calendar event are missing from the public calendar feed");
    }

    @Test
    void givenCalendarInactive_whenGenerating_thenNoFileAndNoFeedCall() throws Exception {
        // given
        properties.getCalendar().setEnabled(false);

        // when
        var next = generator.generate(root, List.of(), "", "", result);

        // then
        assertThat(next).as("next event for the home page").isNull();
        assertThat(root.resolve("calendar.html")).as("calendar page").doesNotExist();
        verifyNoInteractions(feeds, raceLinks);
        assertThat(result.getWarnings()).as("warnings").isEmpty();
        assertThat(result.getPagesGenerated()).as("pages").isZero();
    }

    @Test
    void givenSubscribeLinks_whenGenerating_thenWebcalAndGoogleHrefsAreVerbatim() throws Exception {
        // given
        feed();

        // when
        var page = generate();

        // then
        assertThat(page.selectFirst("#calendar-subscribe").attr("href"))
                .isEqualTo("webcal://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics");
        assertThat(page.selectFirst("#calendar-google").attr("href")).isEqualTo(GOOGLE);
        assertThat(page.select("#calendar-empty").hasAttr("hidden")).as("empty notice hidden").isFalse();
    }

    @Test
    void givenCappedFeed_whenGenerating_thenTruncationWarning() throws Exception {
        // given
        when(feeds.load(NOW)).thenReturn(CalendarFeed.available(
                List.of(timed("race-1@google.com", "Race", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z")),
                "more than 2000 occurrences, keeping the earliest", Instant.parse("2027-01-08T20:30:00Z")));

        // when
        var page = generate();

        // then
        assertThat(result.getWarnings())
                .containsExactly("Calendar feed truncated: more than 2000 occurrences, keeping the earliest");
        assertThat(page.select("#calendar-events .calendar-event")).as("kept events are still written").hasSize(1);
    }

    @Test
    void givenEarlyStop_whenGenerating_thenTruncationWarningNamesEventsAndCut() throws Exception {
        // given
        when(feeds.load(NOW)).thenReturn(CalendarFeed.available(List.of(),
                "event(s) a@google.com, b@google.com stopped expanding early; nothing from 2027-02-01T00:00:01Z on is shown",
                Instant.parse("2027-02-01T00:00:01Z")));

        // when
        generate();

        // then
        assertThat(result.getWarnings()).containsExactly("Calendar feed truncated: event(s) a@google.com, b@google.com"
                + " stopped expanding early; nothing from 2027-02-01T00:00:01Z on is shown");
    }

    @Test
    void givenTruncatedFeed_whenGenerating_thenOnlyRacesBeforeTheCutCountAsMissing() throws Exception {
        // given
        when(feeds.load(NOW)).thenReturn(CalendarFeed.available(
                List.of(timed("present@google.com", "Present", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z")),
                "more than 2000 occurrences, keeping the earliest", Instant.parse("2027-01-10T00:00:00Z")));
        when(raceLinks.resolve(any())).thenReturn(List.of(
                new RaceLink("present@google.com", "season/s1/matchday/md-1.html", Instant.parse("2027-01-08T20:30:00Z")),
                new RaceLink("before-cut@google.com", "season/s1/matchday/md-2.html", Instant.parse("2027-01-09T20:30:00Z")),
                new RaceLink("after-cut@google.com", "season/s1/matchday/md-3.html", Instant.parse("2027-01-15T20:30:00Z"))));

        // when
        generate();

        // then
        assertThat(result.getWarnings()).as("a race after the cut is not reported missing").containsExactly(
                "Calendar feed truncated: more than 2000 occurrences, keeping the earliest",
                "1 races with a calendar event are missing from the public calendar feed");
    }

    @Test
    void givenUpcomingEvents_whenGenerating_thenTheNextOneIsReturnedForTheHomePage() throws Exception {
        // given
        feed(timed("a@google.com", "Ended", "2026-12-19T20:00:00Z", "2026-12-19T21:30:00Z"),
                timed("b@google.com", "Next", "2027-01-08T20:30:00Z", "2027-01-08T22:00:00Z"));

        // when
        var next = generator.generate(root, List.of(), "", "", result);

        // then
        assertThat(next.shown().title()).isEqualTo("Next");
        verify(feeds).load(NOW);
    }

    @Test
    void givenUnavailableFeed_whenGenerating_thenNoNextEventIsReturned() throws Exception {
        // given
        when(feeds.load(NOW)).thenReturn(CalendarFeed.unavailable("feed download timed out"));

        // when / then
        assertThat(generator.generate(root, List.of(), "", "", result)).isNull();
    }

    private void feed(CalendarOccurrence... occurrences) {
        when(feeds.load(NOW)).thenReturn(CalendarFeed.available(List.of(occurrences)));
    }

    private static CalendarOccurrence timed(String uid, String title, String start, String end) {
        return new CalendarOccurrence(uid, Instant.parse(start), Instant.parse(end), null, null, false, title, null, null);
    }

    private Document generate() throws Exception {
        generator.generate(root, List.of(), "", "", result);
        return Jsoup.parse(Files.readString(root.resolve("calendar.html")));
    }
}
