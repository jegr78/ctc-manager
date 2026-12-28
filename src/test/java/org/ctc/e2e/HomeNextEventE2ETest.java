package org.ctc.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Clock.InstallOptions;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.AriaRole;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
    private static final List<String> FIXTURE_TITLES = List.of("Teams Signup Deadline", "Match Day 1", "Test_Race of the weekend", LONG_TITLE);
    private static final Pattern WEEKEND = Pattern.compile("^Fri,? 19( March)? – Sun,? 21 March 2027$");
    private static final String NO_DATE_RANGES = "delete Intl.DateTimeFormat.prototype.formatRange";
    private static final Path EVIDENCE = Path.of("target/failsafe-reports/next-event");

    @Autowired private TemplateEngine engine;
    @Autowired private SitePublicationService publication;
    @TempDir Path root;

    @BeforeEach
    void writeSite() throws IOException {
        write(null, timed("Teams Signup Deadline", "2027-01-31T22:00:00Z", DEADLINE_END.toString()),
                allDay("Match Day 1", "2027-03-19", "2027-03-22"),
                timed("Test_Race of the weekend", "2027-03-20T19:30:00Z", "2027-03-20T21:00:00Z"),
                timed(LONG_TITLE, "2027-04-10T18:30:00Z", "2027-04-10T20:00:00Z"));
        Files.createDirectories(EVIDENCE);
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenUpcomingEvents_whenOpeningHome_thenOnlyTheNextOneIsShownInLocalTime(int width) {
        // given / when
        visit(BERLIN, GENERATED, width, page -> {
            // then
            assertShown(page, "31", "Jan", "Teams Signup Deadline", "in 34 days");
            assertThat(time(page)).hasText(Pattern.compile("^Sunday,? 31 January 2027, 23:00 CET$"));
            assertThat(time(page)).hasAttribute("datetime", "2027-01-31T22:00:00Z");
            assertOnlyVisible(page, "Teams Signup Deadline");
            shoot(page, "timed-" + width);
        });
    }

    @Test
    void givenTheKeyboard_whenOpeningTheStrip_thenItIsOneNamedLinkToTheCalendarWithVisibleFocus() {
        visit(BERLIN, GENERATED, 1440, page -> {
            // given
            var region = page.getByRole(AriaRole.REGION, new Page.GetByRoleOptions().setName("Next event").setExact(true));
            var link = region.getByRole(AriaRole.LINK);
            assertThat(link).hasAccessibleName(Pattern.compile("^Next event Teams Signup Deadline Sunday,? 31 January 2027, 23:00 CET in 34 days Full calendar →$"));
            link.focus();

            // when
            page.keyboard().press("Shift+Tab");
            page.keyboard().press("Tab");

            // then
            assertThat(link).isFocused();
            assertThat(link).hasCSS("outline-style", "solid");
            assertThat(link).hasCSS("outline-offset", "-6px");
            page.keyboard().press("Enter");
            assertThat(page).hasURL(SITE + "calendar.html");
        });
    }

    @Test
    void givenVisitorInTokyo_whenOpeningHome_thenTileAndTimeAreOnTheLocalDay() {
        // given / when
        visit("Asia/Tokyo", GENERATED, 1440, page -> {
            // then
            assertShown(page, "1", "Feb", "Teams Signup Deadline", "in 34 days");
            assertThat(time(page)).hasText(Pattern.compile("^Monday,? 1 February 2027, 07:00 GMT\\+9$"));
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Asia/Tokyo    | 2027-03-20T16:00:00Z | ^Sat,? 20 March 2027, 23:30 GMT\\+9 – Sun,? 21 March 2027, 01:00 GMT\\+9$
            Asia/Tokyo    | 2027-03-20T15:00:00Z | ^Saturday,? 20 March 2027, 23:30 GMT\\+9$
            Europe/Berlin | 2027-03-20T16:00:00Z | ^Saturday,? 20 March 2027, 15:30 CET$
            """)
    void givenARaceIntoTheNight_whenItEndsOnAnotherLocalDay_thenTheEndIsShownAsWell(String zone, String end, String expected) throws IOException {
        // given
        write(null, timed("Test_Night race", "2027-03-20T14:30:00Z", end));

        // when
        visit(zone, GENERATED, 1440, page ->
                // then
                assertThat(time(page)).hasText(Pattern.compile(expected)));
    }

    @Test
    void givenAnOpenPage_whenTheEventEnds_thenTheFollowingOneTakesItsPlace() {
        visitRunning(DEADLINE_END.minusSeconds(90), page -> {
            // given
            assertThat(title(page)).hasText("Teams Signup Deadline");
            assertThat(countdown(page)).hasText("Live now");

            // when
            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            // then
            assertShown(page, "19", "Mar", "Match Day 1", "in 47 days");
            assertOnlyVisible(page, "Match Day 1");
        });
    }

    @Test
    void givenAnOpenPage_whenTheLastEventEnds_thenTheStripLeavesNoGap() {
        visitRunning(Instant.parse("2027-04-10T19:58:30Z"), page -> {
            // given
            assertThat(countdown(page)).hasText("Live now");

            // when
            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            // then
            assertThat(page.locator("section[aria-label='Next event']")).isHidden();
            assertThat(page.locator(".landing-about").boundingBox().y).as("text follows the hero").isEqualTo(bottom(page, ".landing-hero"));
        });
    }

    @Test
    void givenABrowserWithoutDateRanges_whenOpeningHomeInFrontOfAWeekend_thenTheStripIsComplete() {
        // given / when
        open(BERLIN, 1440, page -> {
            page.addInitScript(NO_DATE_RANGES);
            page.clock().setFixedTime(Instant.parse("2027-03-15T12:00:00Z").toEpochMilli());
        }, page -> {
            // then
            assertShown(page, "19", "Mar", "Match Day 1", "in 4 days");
            assertThat(time(page)).hasText(Pattern.compile("^Fri,? 19 March 2027 – Sun,? 21 March 2027$"));
        });
    }

    @Test
    void givenABrowserWithoutDateRanges_whenTheEventEndsOnAnOpenPage_thenTheWeekendTakesItsPlaceAndUpdatesGoOn() {
        open(BERLIN, 1440, page -> {
            // given
            page.addInitScript(NO_DATE_RANGES);
            page.clock().install(new InstallOptions().setTime(DEADLINE_END.minusSeconds(90).toEpochMilli()));
        }, page -> {
            // when
            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            // then
            assertShown(page, "19", "Mar", "Match Day 1", "in 47 days");
            assertThat(time(page)).hasText(Pattern.compile("^Fri,? 19 March 2027 – Sun,? 21 March 2027$"));
            page.clock().runFor(Duration.ofHours(1).toMillis());
            assertThat(countdown(page)).hasText("in 46 days");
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
        // given / when
        visit(zone, Instant.parse(now), 1440, page -> {
            // then
            assertShown(page, "19", "Mar", "Match Day 1", countdown);
            assertThat(time(page)).hasText(WEEKEND);
            assertThat(time(page)).hasAttribute("datetime", "2027-03-19");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            1440 | 2027-03-15T12:00:00Z | in 4 days | all-day
            390  | 2027-03-15T12:00:00Z | in 4 days | all-day
            1440 | 2027-03-20T20:00:00Z | Live now  | live
            390  | 2027-03-20T20:00:00Z | Live now  | live
            """)
    void givenARaceWithinAMatchdayWeekend_whenOpeningHome_thenTheWeekendCoversIt(int width, String now, String countdown, String name) {
        // given / when
        visit(BERLIN, Instant.parse(now), width, page -> {
            // then
            assertShown(page, "19", "Mar", "Match Day 1", countdown);
            assertThat(time(page)).hasText(WEEKEND);
            assertOnlyVisible(page, "Match Day 1");
            shoot(page, name + "-" + width);
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            2027-01-29T22:00:00Z | in 2 days
            2027-01-29T22:01:00Z | in 1 day 23 hours
            2027-01-30T21:00:00Z | in 1 day 1 hour
            2027-01-30T21:01:00Z | in 1 day
            2027-01-30T22:00:00Z | in 1 day
            2027-01-30T22:00:01Z | in 1 day
            2027-01-30T22:01:00Z | in 23 hours 59 minutes
            2027-01-31T17:00:00Z | in 5 hours
            2027-01-31T20:59:00Z | in 1 hour 1 minute
            2027-01-31T21:18:00Z | in 42 minutes
            2027-01-31T21:59:30Z | in 1 minute
            2027-01-31T22:00:00Z | Live now
            """)
    void givenATimedEvent_whenItComesCloser_thenTheCountdownGetsFiner(String now, String expected) {
        // given / when
        visit(BERLIN, Instant.parse(now), 1440, page ->
                // then
                assertThat(countdown(page)).hasText(expected));
    }

    @Test
    void givenTheClocksChangeInBetween_whenOpeningHome_thenDaysAndTimezoneStayRight() throws IOException {
        // given
        write(null, allDay("Test_After the change", "2027-03-29", "2027-03-30"));

        // when
        visit(BERLIN, Instant.parse("2027-03-26T23:30:00Z"), 1440, page ->
                // then
                assertShown(page, "29", "Mar", "Test_After the change", "in 2 days"));
        write(null, timed("Test_Summer race", "2027-03-28T18:00:00Z", "2027-03-28T19:30:00Z"));
        visit(BERLIN, Instant.parse("2027-03-27T18:00:00Z"), 1440, page -> {
            assertThat(time(page)).hasText(Pattern.compile("^Sunday,? 28 March 2027, 20:00 (CEST|GMT\\+2)$"));
            assertThat(countdown(page)).hasText("in 1 day");
        });
    }

    @Test
    void givenTwoEventsWithTheSameStart_whenTheFirstOfTheFeedEnds_thenTheOtherFollowsOnBothPages() throws IOException {
        // given
        write(null, timed("Test_First of the feed", "2027-02-01T20:00:00Z", "2027-02-01T21:00:00Z"),
                timed("Test_Second of the feed", "2027-02-01T20:00:00Z", "2027-02-01T22:00:00Z"));

        for (var expected : List.of(List.of("2027-02-01T20:59:00Z", "Test_First of the feed"), List.of("2027-02-01T21:00:00Z", "Test_Second of the feed"))) {
            // when
            visit(BERLIN, Instant.parse(expected.getFirst()), 1440, page -> {
                // then
                assertThat(title(page)).hasText(expected.getLast());
                page.navigate(SITE + "calendar.html");
                assertThat(calendarTitle(page)).hasText(expected.getLast());
            });
        }
    }

    @Test
    void givenAnEventWithoutLength_whenItsTimeComes_thenItIsOverAtOnce() throws IOException {
        // given
        write(null, timed("Test_Deadline", "2027-02-01T20:00:00Z", "2027-02-01T20:00:00Z"),
                timed("Test_Race", "2027-02-02T20:00:00Z", "2027-02-02T21:30:00Z"));

        // when / then
        visit(BERLIN, Instant.parse("2027-02-01T19:59:00Z"), 1440, page -> {
            assertShown(page, "1", "Feb", "Test_Deadline", "in 1 minute");
            assertThat(time(page)).hasText(Pattern.compile("^Monday,? 1 February 2027, 21:00 CET$"));
        });
        visit(BERLIN, Instant.parse("2027-02-01T20:00:00Z"), 1440, page -> assertShown(page, "2", "Feb", "Test_Race", "in 1 day"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"America/Los_Angeles", "Pacific/Pago_Pago", BERLIN, "Asia/Tokyo", "Pacific/Kiritimati"})
    void givenAnyMoment_whenOpeningBothPages_thenTheyNameTheSameEvent(String zone) {
        // given
        for (var now : List.of("2026-12-28T12:00:00Z", "2027-01-31T22:29:00Z", "2027-01-31T22:30:00Z", "2027-03-20T20:00:00Z",
                "2027-03-21T10:30:00Z", "2027-03-22T06:30:00Z", "2027-03-22T10:30:00Z", "2027-03-22T12:00:00Z")) {
            visit(zone, Instant.parse(now), 1440, page -> {
                var home = title(page).textContent();
                var live = countdown(page).textContent().equals("Live now");

                // when
                page.navigate(SITE + "calendar.html");

                // then
                assertThat(calendarTitle(page)).hasText(home);
                assertThat(page.locator("#calendar-next .calendar-countdown-live")).hasCount(live ? 1 : 0);
            });
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1440, 390})
    void givenNoJavascript_whenOpeningHome_thenOneEventIsShownInUtcWithoutCountdown(int width) {
        // given
        var options = new Browser.NewContextOptions().setJavaScriptEnabled(false).setTimezoneId("Asia/Tokyo").setViewportSize(width, 844);
        try (var visitor = serve(browser.newContext(options))) {
            var page = visitor.newPage();

            // when
            page.navigate(SITE + "index.html");

            // then
            assertThat(page.locator("#next-event-day")).hasText("31");
            assertThat(title(page)).hasText("Teams Signup Deadline");
            assertThat(time(page)).hasText("Sunday, 31 January 2027, 22:00 UTC");
            assertThat(countdown(page)).isHidden();
            assertOnlyVisible(page, "Teams Signup Deadline");
            shoot(page, "no-javascript-" + width);
        }
    }

    @ParameterizedTest
    @CsvSource({",long-title", "dQw4w9WgXcQ,trailer"})
    void givenAnyWidth_whenOpeningHome_thenTheStripFillsItBelowTheHeroAndLongTextsWrap(String video, String name) throws IOException {
        // given
        write(video, timed(LONG_TITLE, "2027-04-10T18:30:00Z", "2027-04-10T23:30:00Z"));

        for (int width : List.of(1920, 1440, 769, 768, 721, 390, 320)) {
            // when
            visit(BERLIN, Instant.parse("2027-04-09T18:31:00Z"), width, page -> {
                // then
                assertThat(title(page)).hasText(LONG_TITLE);
                assertThat(page.locator(".home-next img")).hasCount(0);
                assertThat(time(page)).hasText(Pattern.compile("^Sat,? 10 April 2027, 20:30 CEST – Sun,? 11 April 2027, 01:30 CEST$"));
                assertThat(countdown(page)).hasText("in 23 hours 59 minutes");
                var box = page.locator(".home-next").boundingBox();
                assertThat(box.x).as("left edge at %d px", width).isZero();
                assertThat(box.width).as("width at %d px", width).isEqualTo(width);
                assertThat(box.y).as("directly below the hero at %d px", width).isEqualTo(bottom(page, ".landing-hero"));
                assertThat((Boolean) page.evaluate("document.documentElement.scrollWidth > innerWidth")).as("scrolls sideways at %d px", width).isFalse();
                if (width <= 768) {
                    assertThat(page.locator(".home-next-date").boundingBox().y).as("tile starts with the text at %d px", width)
                            .isEqualTo(page.locator(".home-next-date + span").boundingBox().y);
                }
                if (width == 1440 || width <= 390) shoot(page, name + "-" + width);
            });
        }
    }

    @ParameterizedTest
    @CsvSource({"2027-01-31T21:59:59Z,true", "2027-01-31T22:00:00Z,false", ",true"})
    void givenTheClosingTimeOfTheSignups_whenOpeningHome_thenTheButtonEndsWithIt(Instant now, boolean shown) throws IOException {
        // given
        var season = new org.ctc.domain.model.Season();
        season.setSignupClosesAt(now == null ? null : Instant.parse("2027-01-31T22:00:00Z"));
        var home = new Context(Locale.ENGLISH);
        home.setVariable("openSignup", season);
        new TemplateWriter(engine, null, new SiteProperties(), new org.ctc.sitegen.SignupPageProperties("https://app.example.test", null))
                .write("site/index", home, root.resolve("index.html"), root, "", "");

        // when
        visit(BERLIN, now == null ? GENERATED : now, 390, page -> {
            // then
            assertThat(page.locator("#home-signup")).isVisible(new com.microsoft.playwright.assertions.LocatorAssertions.IsVisibleOptions().setVisible(shown));
            assertThat(page.locator("#explore-cup a[href='./signup.html']")).isVisible();
        });
    }

    @Test
    void givenThePrivatePreview_whenOpeningTheSnapshot_thenTheStripWorksInTheSandboxedFrame() throws IOException {
        // given
        var snapshot = publication.capture(root);
        try (var visitor = browser.newContext(new Browser.NewContextOptions().setTimezoneId(BERLIN).setLocale("en-GB"))) {
            var page = visitor.newPage();
            page.clock().setFixedTime(MATCHDAY_WEEKEND.toEpochMilli());

            // when
            page.navigate(url("/admin/generate?snapshot=" + snapshot.id()));

            // then
            var frame = page.frameLocator("iframe[title='Private website snapshot preview']");
            assertThat(frame.locator("#next-event-title")).hasText("Match Day 1");
            assertThat(frame.locator("#next-event-countdown")).hasText("Live now");
            frame.locator(".home-next").click();
            assertThat(frame.locator("#calendar-next")).containsText("Match Day 1");
        }
    }

    private static void assertOnlyVisible(Page page, String expected) {
        var text = page.locator("body").innerText();
        assertThat(FIXTURE_TITLES.stream().filter(text::contains)).as("visible events").containsExactly(expected);
    }

    private static void assertShown(Page page, String day, String month, String title, String countdown) {
        assertThat(page.locator("#next-event-day")).hasText(day);
        assertThat(page.locator("#next-event-month")).hasText(month);
        assertThat(title(page)).hasText(title);
        assertThat(countdown(page)).hasText(countdown);
        assertThat(countdown(page)).isVisible();
    }

    private static Locator title(Page page) { return page.locator("#next-event-title"); }

    private static Locator calendarTitle(Page page) { return page.locator("#calendar-next .calendar-next-title"); }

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
        open(BERLIN, 1440, page -> page.clock().install(new InstallOptions().setTime(now.toEpochMilli())), check);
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
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static CalendarOccurrence timed(String title, String start, String end) {
        return new CalendarOccurrence(title, Instant.parse(start), Instant.parse(end), null, null, false, title, null, null);
    }

    private static CalendarOccurrence allDay(String title, String start, String end) {
        return new CalendarOccurrence(title, null, null, LocalDate.parse(start), LocalDate.parse(end), true, title, null, null);
    }
}
