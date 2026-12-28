package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.ctc.sitegen.CalendarPageGenerator;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.sitegen.TemplateWriter;
import org.ctc.sitegen.calendar.CalendarFeed;
import org.ctc.sitegen.calendar.CalendarFeedService;
import org.ctc.sitegen.calendar.CalendarOccurrence;
import org.ctc.sitegen.calendar.CalendarRaceLinks;
import org.ctc.sitegen.publication.SitePublicationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaTypeFactory;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/** Opens the home page and the calendar page written from one stubbed feed. */
@Tag("e2e")
class HomeNextEventE2ETest extends PlaywrightConfig {

    private static final String SITE = "http://next-event.test/";
    private static final String BERLIN = "Europe/Berlin";
    private static final Instant GENERATED = Instant.parse("2026-12-28T12:00:00Z");
    private static final Instant DEADLINE_END = Instant.parse("2027-01-31T22:30:00Z");
    private static final Instant MATCHDAY_WEEKEND = Instant.parse("2027-03-20T12:00:00Z");
    private static final String LONG_TITLE = "Test_<img src=x onerror=alert(1)> Grand final of the season with an unusually long name "
            + "Donaudampfschifffahrtsgesellschaftskapitaensmuetzenabzeichen";
    private static final Path EVIDENCE = Path.of("target/failsafe-reports/next-event");

    @Autowired private TemplateEngine engine;
    @Autowired private SitePublicationService publication;
    @TempDir Path root;

    @BeforeEach
    void writeSite() throws IOException {
        write(null, timed("Teams Signup Deadline", "2027-01-31T22:00:00Z", DEADLINE_END.toString()),
                new CalendarOccurrence("md1", null, null, LocalDate.parse("2027-03-19"), LocalDate.parse("2027-03-22"), true, "Match Day 1", null, null),
                timed("Test_Race of the weekend", "2027-03-20T19:30:00Z", "2027-03-20T21:00:00Z"),
                timed(LONG_TITLE, "2027-04-10T18:30:00Z", "2027-04-10T20:00:00Z"));
        Files.createDirectories(EVIDENCE);
    }

    @Test
    void givenUpcomingEvents_whenOpeningHome_thenOnlyTheNextOneIsShownInLocalTimeAndLeadsToTheCalendar() {
        visit(BERLIN, GENERATED, 1440, page -> {
            assertThat(page.locator(".home-next:visible")).hasCount(1);
            assertShown(page, "31", "Jan", "Teams Signup Deadline", "in 34 days");
            assertThat(time(page)).hasText(Pattern.compile("^Sunday,? 31 January 2027, 23:00$"));
            assertThat(time(page)).hasAttribute("datetime", "2027-01-31T22:00:00Z");
            assertThat(page.locator("body")).not().containsText("Match Day 1", new com.microsoft.playwright.assertions.LocatorAssertions.ContainsTextOptions().setUseInnerText(true));
            var link = page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions()
                    .setName(Pattern.compile("^Next event Teams Signup Deadline Sunday,? 31 January 2027, 23:00 in 34 days Full calendar →$")));
            assertThat(link).hasCount(1);
            link.focus();
            page.keyboard().press("Shift+Tab");
            page.keyboard().press("Tab");
            assertThat(link).isFocused();
            assertThat(link).hasCSS("outline-style", "solid");
            assertThat(link).hasCSS("outline-offset", "-6px");
            link.click();
            assertThat(page).hasURL(SITE + "calendar.html");
        });
    }

    @Test
    void givenVisitorInTokyo_whenOpeningHome_thenTileAndTimeAreOnTheLocalDay() {
        visit("Asia/Tokyo", GENERATED, 1440, page -> {
            assertShown(page, "1", "Feb", "Teams Signup Deadline", "in 34 days");
            assertThat(time(page)).hasText(Pattern.compile("^Monday,? 1 February 2027, 07:00$"));
        });
    }

    @Test
    void givenAnOpenPage_whenTheEventEnds_thenTheFollowingOneTakesItsPlace() {
        visitRunning(DEADLINE_END.minusSeconds(90), page -> {
            assertThat(title(page)).hasText("Teams Signup Deadline");
            assertThat(countdown(page)).hasText("Live now");

            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            assertShown(page, "19", "Mar", "Match Day 1", "in 47 days");
            assertThat(page.locator(".home-next:visible")).hasCount(1);
        });
    }

    @Test
    void givenAnOpenPage_whenTheLastEventEnds_thenTheStripLeavesNoGap() {
        visitRunning(Instant.parse("2027-04-10T19:58:30Z"), page -> {
            assertThat(countdown(page)).hasText("Live now");

            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            assertThat(page.locator(".home-next")).isHidden();
            double heroEnd = bottom(page, ".landing-hero");
            assertThat(page.locator(".landing-about").boundingBox().y).as("text follows the hero").isEqualTo(heroEnd);
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            America/Los_Angeles | 2027-03-18T12:00:00Z | in 1 day
            America/Los_Angeles | 2027-03-19T06:59:00Z | in 1 day
            America/Los_Angeles | 2027-03-19T07:00:00Z | Live now
            America/Los_Angeles | 2027-03-22T06:59:00Z | Live now
            Asia/Tokyo          | 2027-03-15T12:00:00Z | in 4 days
            Asia/Tokyo          | 2027-03-18T14:59:00Z | in 1 day
            Asia/Tokyo          | 2027-03-18T15:00:00Z | Live now
            Asia/Tokyo          | 2027-03-21T14:59:00Z | Live now
            Pacific/Kiritimati  | 2027-03-15T12:00:00Z | in 3 days
            Pacific/Pago_Pago   | 2027-03-15T12:00:00Z | in 4 days
            """)
    void givenAMatchdayWeekend_whenOpeningAnywhere_thenItsDaysNeverShift(String zone, String now, String countdown) {
        visit(zone, Instant.parse(now), 1440, page -> {
            assertShown(page, "19", "Mar", "Match Day 1", countdown);
            assertThat(time(page)).hasText(Pattern.compile("^Fri,? 19( March)? – Sun,? 21 March 2027$"));
            assertThat(time(page)).hasAttribute("datetime", "2027-03-19");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            2027-01-29T23:30:00Z | in 1 day
            2027-01-29T22:01:00Z | in 1 day
            2027-01-29T22:00:00Z | in 2 days
            2027-01-30T22:00:00Z | in 1 day
            2027-01-30T22:00:01Z | in 1 day
            2027-01-30T22:01:00Z | in 23 hours 59 minutes
            2027-01-31T17:00:00Z | in 5 hours
            2027-01-31T20:59:00Z | in 1 hour 1 minute
            2027-01-31T21:18:00Z | in 42 minutes
            2027-01-31T21:59:30Z | in 1 minute
            2027-01-31T22:00:00Z | Live now
            """)
    void givenATimedEvent_whenItComesCloser_thenTheCountdownNamesDaysThenHoursAndMinutes(String now, String expected) {
        visit(BERLIN, Instant.parse(now), 1440, page -> assertThat(countdown(page)).hasText(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"America/Los_Angeles", "Pacific/Pago_Pago", BERLIN, "Asia/Tokyo", "Pacific/Kiritimati"})
    void givenAnyMoment_whenOpeningBothPages_thenTheyNameTheSameEvent(String zone) {
        for (var now : List.of("2026-12-28T12:00:00Z", "2027-01-31T22:29:00Z", "2027-01-31T22:30:00Z", "2027-03-20T20:00:00Z",
                "2027-03-21T10:30:00Z", "2027-03-22T06:30:00Z", "2027-03-22T10:30:00Z", "2027-03-22T12:00:00Z")) {
            visit(zone, Instant.parse(now), 1440, page -> {
                var home = title(page).textContent();
                var live = countdown(page).textContent().equals("Live now");
                page.navigate(SITE + "calendar.html");
                assertThat(page.locator("#calendar-next .calendar-next-title")).hasText(home);
                assertThat(page.locator("#calendar-next .calendar-countdown-live")).hasCount(live ? 1 : 0);
            });
        }
    }

    @Test
    void givenNoJavascript_whenOpeningHome_thenOneEventIsShownInUtcWithoutCountdown() {
        for (int width : List.of(1440, 390)) {
            var options = new Browser.NewContextOptions().setJavaScriptEnabled(false).setTimezoneId("Asia/Tokyo").setViewportSize(width, 844);
            try (var visitor = serve(browser.newContext(options))) {
                var page = visitor.newPage();
                page.navigate(SITE + "index.html");
                assertThat(page.locator(".home-next:visible")).hasCount(1);
                assertThat(page.locator("#next-event-day")).hasText("31");
                assertThat(title(page)).hasText("Teams Signup Deadline");
                assertThat(time(page)).hasText("Sunday, 31 January 2027, 22:00 UTC");
                assertThat(countdown(page)).isHidden();
                assertThat(page.getByText("Match Day 1")).hasCount(0);
                shoot(page, "no-javascript-" + width);
            }
        }
    }

    @Test
    void givenAnyWidth_whenOpeningHome_thenTheStripFillsItBelowTheHeroAndLongTitlesWrap() throws IOException {
        for (var video : new String[]{null, "dQw4w9WgXcQ"}) {
            if (video != null) write(video, timed(LONG_TITLE, "2027-04-10T18:30:00Z", "2027-04-10T20:00:00Z"));
            for (int width : List.of(1920, 1440, 769, 768, 721, 390, 320)) {
                visit(BERLIN, Instant.parse("2027-04-09T18:31:00Z"), width, page -> {
                    assertThat(title(page)).hasText(LONG_TITLE);
                    assertThat(page.locator(".home-next img")).hasCount(0);
                    assertThat(countdown(page)).hasText("in 23 hours 59 minutes");
                    var box = page.locator(".home-next").boundingBox();
                    assertThat(box.x).as("left edge at %d px", width).isZero();
                    assertThat(box.width).as("width at %d px", width).isEqualTo(width);
                    assertThat(box.y).as("directly below the hero at %d px", width).isEqualTo(bottom(page, ".landing-hero"));
                    assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth > innerWidth")).as("scrolls sideways at %d px", width).isFalse();
                    if (width == 1440 || width == 320) shoot(page, (video == null ? "long-title-" : "trailer-") + width);
                });
            }
        }
    }

    @Test
    void givenThePrivatePreview_whenOpeningTheSnapshot_thenTheStripWorksInTheSandboxedFrame() throws IOException {
        var snapshot = publication.capture(root);
        try (var visitor = browser.newContext(new Browser.NewContextOptions().setTimezoneId(BERLIN).setLocale("en-GB"))) {
            var page = visitor.newPage();
            page.clock().setFixedTime(MATCHDAY_WEEKEND.toEpochMilli());
            page.navigate(url("/admin/generate?snapshot=" + snapshot.id()));
            var frame = page.frameLocator("iframe[title='Private website snapshot preview']");
            assertThat(frame.locator("#next-event-title")).hasText("Match Day 1");
            assertThat(frame.locator("#next-event-countdown")).hasText("Live now");
            frame.locator(".home-next").click();
            assertThat(frame.locator("#calendar-next")).containsText("Match Day 1");
        }
    }

    @Test
    void givenDesktopAndMobile_whenShowingEachKindOfEvent_thenTheStripIsRecorded() {
        for (int width : List.of(1440, 390)) {
            visit(BERLIN, GENERATED, width, page -> {
                assertThat(countdown(page)).hasText("in 34 days");
                shoot(page, "timed-" + width);
            });
            visit(BERLIN, Instant.parse("2027-03-15T12:00:00Z"), width, page -> {
                assertThat(countdown(page)).hasText("in 4 days");
                shoot(page, "all-day-" + width);
            });
            visit(BERLIN, MATCHDAY_WEEKEND, width, page -> {
                assertThat(countdown(page)).hasText("Live now");
                shoot(page, "live-" + width);
            });
        }
    }

    private static void assertShown(Page page, String day, String month, String title, String countdown) {
        assertThat(page.locator("#next-event-day")).hasText(day);
        assertThat(page.locator("#next-event-month")).hasText(month);
        assertThat(title(page)).hasText(title);
        assertThat(countdown(page)).hasText(countdown);
        assertThat(countdown(page)).isVisible();
    }

    private static Locator title(Page page) { return page.locator("#next-event-title"); }

    private static Locator time(Page page) { return page.locator("#next-event-time"); }

    private static Locator countdown(Page page) { return page.locator("#next-event-countdown"); }

    private static double bottom(Page page, String selector) {
        var box = page.locator(selector).boundingBox();
        return box.y + box.height;
    }

    private static void shoot(Page page, String name) {
        page.screenshot(new Page.ScreenshotOptions().setPath(EVIDENCE.resolve(name + ".png")));
    }

    private void visit(String zone, Instant now, int width, Consumer<Page> check) {
        open(zone, width, page -> page.clock().setFixedTime(now.toEpochMilli()), check);
    }

    private void visitRunning(Instant now, Consumer<Page> check) {
        open(BERLIN, 1440, page -> page.clock().install(new com.microsoft.playwright.Clock.InstallOptions().setTime(now.toEpochMilli())), check);
    }

    private void open(String zone, int width, Consumer<Page> clock, Consumer<Page> check) {
        var options = new Browser.NewContextOptions().setTimezoneId(zone).setLocale("en-GB").setViewportSize(width, 900);
        try (var visitor = serve(browser.newContext(options))) {
            var page = visitor.newPage();
            var errors = new ArrayList<String>();
            page.onPageError(errors::add);
            clock.accept(page);
            page.navigate(SITE + "index.html");
            check.accept(page);
            assertThat(errors).as("script errors").isEmpty();
        }
    }

    private BrowserContext serve(BrowserContext visitor) {
        visitor.route("**/*", route -> {
            var address = URI.create(route.request().url());
            var file = root.resolve(address.getPath().substring(1));
            if (!SITE.startsWith("http://" + address.getHost()) || !Files.isRegularFile(file)) {
                route.abort();
                return;
            }
            route.fulfill(new Route.FulfillOptions().setPath(file)
                    .setContentType(MediaTypeFactory.getMediaType(file.getFileName().toString()).orElseThrow().toString()));
        });
        return visitor;
    }

    private void write(String videoId, CalendarOccurrence... occurrences) throws IOException {
        var properties = new SiteProperties();
        properties.getCalendar().setIcsUrl("https://calendar.example.test/basic.ics");
        properties.getCalendar().setSubscribeUrl("https://calendar.example.test/subscribe");
        var feeds = mock(CalendarFeedService.class);
        when(feeds.load(any())).thenReturn(CalendarFeed.available(List.of(occurrences)));
        var writer = new TemplateWriter(engine, null, properties, null);
        var next = new CalendarPageGenerator(feeds, mock(CalendarRaceLinks.class), properties, writer, Clock.fixed(GENERATED, ZoneOffset.UTC))
                .generate(root, List.of(), "", "", new SiteGeneratorService.GenerationResult());
        var home = new Context(Locale.ENGLISH);
        home.setVariable("currentPage", "home");
        home.setVariable("videoId", videoId);
        home.setVariable("nextEvent", next);
        writer.write("site/index", home, root.resolve("index.html"), root, "", "");
        Path assets = Path.of("src/main/resources/static/site");
        try (var files = Files.walk(assets)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                var target = root.resolve("assets").resolve(assets.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static CalendarOccurrence timed(String title, String start, String end) {
        return new CalendarOccurrence(title, Instant.parse(start), Instant.parse(end), null, null, false, title, null, null);
    }
}
