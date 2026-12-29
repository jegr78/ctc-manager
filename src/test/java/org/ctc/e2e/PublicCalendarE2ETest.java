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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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
import org.ctc.sitegen.calendar.RaceLink;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseBody;
import org.thymeleaf.TemplateEngine;

@Tag("e2e")
@Import(PublicCalendarE2ETest.CalendarFixtureConfig.class)
class PublicCalendarE2ETest extends PlaywrightConfig {
    private static final String LOS_ANGELES = "America/Los_Angeles";
    private static final String TOKYO = "Asia/Tokyo";
    private static final Instant RACE_START = Instant.parse("2027-01-08T20:30:00Z");
    private static final Instant BEFORE_RACE = Instant.parse("2027-01-05T12:00:00Z");
    private static final String MATCHDAY_HREF = "season/test-calendar/matchday/md-1.html";
    private static final Path EVIDENCE = Path.of("target/failsafe-reports/public-calendar");

    @Test
    void givenLosAngelesBrowser_whenOpeningCalendar_thenTimesAreLocalAndZoneIsNamed() {
        inBrowser(LOS_ANGELES, BEFORE_RACE, page -> {
            assertThat(upcoming(page, "Test_Linked Race")).containsText("12:30");
            assertThat(page.locator("#calendar-next")).containsText("12:30");
            assertThat(page.locator("#calendar-timezone")).containsText(LOS_ANGELES);
            assertThat(page.locator("#calendar-next")).containsText("starts in 3d 08h");
        });
    }

    @Test
    void givenEventInAnotherYear_whenOpening_thenUpcomingAndNextLabelsNameTheYear() {
        inBrowser(LOS_ANGELES, Instant.parse("2026-12-30T20:00:00Z"), page -> {
            assertThat(upcoming(page, "Test_Linked Race").locator("time")).hasText(Pattern.compile("8 Jan 2027"));
            assertThat(page.locator("#calendar-next time")).hasText(Pattern.compile("8 Jan 2027"));
            assertThat(upcoming(page, "Test_Pick Deadline").locator("time")).hasText(Pattern.compile("15 Jan 2027"));
        });
    }

    @Test
    void givenEventInTheCurrentYear_whenOpening_thenLabelsOmitTheYear() {
        inBrowser(LOS_ANGELES, BEFORE_RACE, page -> {
            assertThat(upcoming(page, "Test_Linked Race").locator("time")).not().containsText("2027");
            assertThat(page.locator("#calendar-next time")).not().containsText("2027");
        });
    }

    @Test
    void givenTokyoBrowser_whenEventAt2330UtcOnMonthEnd_thenItSitsOnNextLocalDay() {
        inBrowser(TOKYO, BEFORE_RACE, page -> {
            assertThat(page.locator("#calendar-month-title")).hasText("January 2027");
            assertThat(day(page, "2027-01-31")).not().containsText("Test_Month End Race");
            page.locator("#calendar-month-next").click();
            assertThat(page.locator("#calendar-month-title")).hasText("February 2027");
            var cell = day(page, "2027-02-01");
            assertThat(cell).containsText("Test_Month End Race");
            assertThat(cell.locator("button")).hasAttribute("aria-label", Pattern.compile(", 1 event: Test_Month End Race$"));
            cell.locator("button").click();
            assertThat(cell.locator("button")).hasAttribute("aria-pressed", "true");
            assertThat(page.locator("#calendar-day-events")).containsText("Test_Month End Race");
            assertThat(page.locator("#calendar-day-events")).containsText("08:30");
            assertThat(page.locator("#calendar-month-next")).isDisabled();
        });
    }

    @Test
    void givenClockDuringEvent_whenOpening_thenEventIsLive() {
        inBrowser(LOS_ANGELES, RACE_START.plusSeconds(30 * 60), page -> {
            assertThat(page.locator("#calendar-next")).containsText("Test_Linked Race");
            assertThat(page.locator("#calendar-next")).containsText("Live now");
            assertThat(upcoming(page, "Test_Linked Race").locator(".calendar-live")).isVisible();
            assertThat(day(page, "2027-01-08").locator(".calendar-day-event.is-live")).containsText("Test_Linked Race");
        });
    }

    @Test
    void givenClockAfterEvent_whenOpening_thenEventMissingFromUpcomingButPastInGrid() {
        inBrowser(LOS_ANGELES, RACE_START.plusSeconds(24 * 3600), page -> {
            assertThat(upcoming(page, "Test_Linked Race")).hasCount(0);
            assertThat(page.locator("#calendar-next")).not().containsText("Test_Linked Race");
            assertThat(page.locator("#calendar-next")).containsText("Test_Pick Deadline");
            assertThat(day(page, "2027-01-08").locator(".calendar-day-event.is-past")).containsText("Test_Linked Race");
            assertThat(page.locator("#calendar-empty")).isHidden();
        });
    }

    @Test
    void givenClockAfterLastEvent_whenOpening_thenNoUpcomingEventsIsShown() {
        inBrowser(LOS_ANGELES, Instant.parse("2027-02-10T00:00:00Z"), page -> {
            assertThat(page.locator("#calendar-empty")).isVisible();
            assertThat(page.locator("#calendar-next")).isHidden();
            assertThat(page.locator("#calendar-upcoming li:visible")).hasCount(0);
        });
    }

    @Test
    void givenLinkedRaceEvent_whenClickingTitle_thenMatchdayPageOpens() {
        inBrowser(LOS_ANGELES, BEFORE_RACE, page -> {
            assertThat(page.locator("#calendar-next a")).hasAttribute("href", "./" + MATCHDAY_HREF);
            upcoming(page, "Test_Linked Race").locator("a", new Locator.LocatorOptions().setHasText("Test_Linked Race")).click();
            assertThat(page).hasURL(url("/public-calendar/" + MATCHDAY_HREF));
            assertThat(page.locator("h1")).hasText("Matchday fixture");
        });
    }

    @Test
    void givenCalendarScript_whenItHasRunOrCannotLoad_thenThePageShowsItsContent() {
        inBrowser(LOS_ANGELES, BEFORE_RACE, page -> {
            // given / when / then
            assertThat(page.locator(".public-calendar")).hasClass(Pattern.compile("is-ready"));

            // when
            page.route("**/calendar.js", com.microsoft.playwright.Route::abort);
            page.reload();

            // then
            assertThat(page.locator("#calendar-all-heading")).isVisible();
            assertThat(page.locator(".public-calendar")).not().hasClass(Pattern.compile("is-ready"));
        });
    }

    @Test
    void givenNoJavascript_whenOpening_thenUtcListIsReadable() {
        try (var nativeContext = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false).setViewportSize(390, 844))) {
            var nativePage = nativeContext.newPage();
            nativePage.navigate(url("/public-calendar/calendar.html"));
            assertThat(nativePage.locator("#calendar-events article.calendar-event")).hasCount(3);
            assertThat(article(nativePage, "Test_Linked Race").locator("time")).hasText("Fri 8 Jan 2027, 20:30 UTC");
            assertThat(article(nativePage, "Test_Linked Race").locator("a")).hasAttribute("href", "./" + MATCHDAY_HREF);
            assertThat(nativePage.locator("#calendar-timezone")).containsText("UTC");
            assertThat(nativePage.locator("#calendar-month-prev")).isHidden();
            assertThat(scrollsHorizontally(nativePage)).as("no-JavaScript page fits 390 px").isFalse();
        }
    }

    @Test
    void givenDesktopAndMobile_whenOpening_thenPageFitsWithoutHorizontalScroll() throws IOException {
        Files.createDirectories(EVIDENCE);
        for (int width : List.of(1440, 390)) {
            inBrowser(LOS_ANGELES, BEFORE_RACE, width, page -> {
                day(page, "2027-01-08").locator("button").click();
                assertThat(page.locator("#calendar-day-events")).containsText("Test_Linked Race");
                assertThat(scrollsHorizontally(page)).as("calendar fits %d px", width).isFalse();
                page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(EVIDENCE.resolve("calendar-" + width + ".png")));
            });
        }
    }

    @Test
    void givenOpenPageAtMonthEnd_whenTheMonthRollsOver_thenTheGridFollowsTheNewMonth() {
        inRunningBrowser(LOS_ANGELES, Instant.parse("2027-02-01T07:58:00Z"), page -> {
            assertThat(page.locator("#calendar-month-title")).hasText("January 2027");
            day(page, "2027-01-31").locator("button").focus();

            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            assertThat(page.locator("#calendar-month-title")).hasText("February 2027");
            var today = page.locator("#calendar-month td.calendar-today");
            assertThat(today).hasAttribute("data-date", "2027-02-01");
            assertThat(today.locator("button")).hasAttribute("aria-pressed", "true");
            assertThat(today.locator("button")).isFocused();
            assertThat(page.locator("#calendar-day-events .calendar-day-heading")).containsText("February");
            assertThat(page.locator("#calendar-month-prev")).isEnabled();
        });
    }

    @Test
    void givenSelectionInAnotherMonth_whenTheMonthRollsOver_thenTheSelectionStays() {
        inRunningBrowser(LOS_ANGELES, Instant.parse("2027-03-01T07:58:00Z"), page -> {
            assertThat(page.locator("#calendar-month-title")).hasText("February 2027");
            page.locator("#calendar-month-prev").click();
            var selected = day(page, "2027-01-15").locator("button");
            selected.click();

            page.clock().runFor(Duration.ofMinutes(3).toMillis());

            assertThat(page.locator("#calendar-month-title")).hasText("January 2027");
            assertThat(selected).hasAttribute("aria-pressed", "true");
            assertThat(selected).isFocused();
            assertThat(page.locator("#calendar-day-events")).containsText("Test_Pick Deadline");
        });
    }

    private void inBrowser(String zone, Instant now, Consumer<Page> check) {
        inBrowser(zone, now, 1440, check);
    }

    private void inBrowser(String zone, Instant now, int width, Consumer<Page> check) {
        var options = new Browser.NewContextOptions().setTimezoneId(zone).setLocale("en-GB").setViewportSize(width, 900);
        try (BrowserContext browserContext = browser.newContext(options)) {
            var browserPage = browserContext.newPage();
            var errors = new ArrayList<String>();
            browserPage.onPageError(errors::add);
            browserPage.clock().setFixedTime(now.toEpochMilli());
            browserPage.navigate(url("/public-calendar/calendar.html"));
            check.accept(browserPage);
            assertThat(errors).as("script errors").isEmpty();
        }
    }

    private void inRunningBrowser(String zone, Instant now, Consumer<Page> check) {
        var options = new Browser.NewContextOptions().setTimezoneId(zone).setLocale("en-GB").setViewportSize(1440, 900);
        try (BrowserContext browserContext = browser.newContext(options)) {
            var browserPage = browserContext.newPage();
            var errors = new ArrayList<String>();
            browserPage.onPageError(errors::add);
            browserPage.clock().install(new com.microsoft.playwright.Clock.InstallOptions().setTime(now.toEpochMilli()));
            browserPage.navigate(url("/public-calendar/calendar.html"));
            check.accept(browserPage);
            assertThat(errors).as("script errors").isEmpty();
        }
    }

    private static boolean scrollsHorizontally(Page target) {
        return (Boolean) target.evaluate("document.documentElement.scrollWidth > innerWidth");
    }

    private static Locator upcoming(Page target, String title) {
        return target.locator("#calendar-upcoming li:visible").filter(new Locator.FilterOptions().setHasText(title));
    }

    private static Locator article(Page target, String title) {
        return target.locator("#calendar-events article.calendar-event").filter(new Locator.FilterOptions().setHasText(title));
    }

    private static Locator day(Page target, String date) {
        return target.locator("#calendar-month [data-date='" + date + "']");
    }

    @TestConfiguration
    static class CalendarFixtureConfig {
        @Bean
        CalendarFixtureController calendarFixtureController(TemplateEngine engine) {
            return new CalendarFixtureController(engine);
        }
    }

    @Controller
    @TestComponent
    static class CalendarFixtureController {
        private final TemplateEngine engine;
        private String calendarHtml;

        CalendarFixtureController(TemplateEngine engine) { this.engine = engine; }

        @GetMapping(value = "/public-calendar/calendar.html", produces = "text/html")
        @ResponseBody
        synchronized String calendarPage() throws IOException {
            if (calendarHtml == null) {
                calendarHtml = render();
            }
            return calendarHtml;
        }

        @GetMapping(value = "/public-calendar/" + MATCHDAY_HREF, produces = "text/html")
        @ResponseBody
        String matchdayPage() {
            return "<!DOCTYPE html><html lang=\"en\"><head><title>Matchday</title></head><body><h1>Matchday fixture</h1></body></html>";
        }

        @GetMapping("/public-calendar/assets/{folder}/{file}")
        ResponseEntity<ClassPathResource> asset(@PathVariable String folder, @PathVariable String file) {
            var resource = new ClassPathResource("static/site/" + folder + "/" + file);
            if (folder.contains("..") || file.contains("..") || !resource.exists()) {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.ok()
                    .contentType(MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM))
                    .body(resource);
        }

        private String render() throws IOException {
            var properties = new SiteProperties();
            properties.getCalendar().setIcsUrl("https://calendar.example.test/basic.ics");
            properties.getCalendar().setSubscribeUrl("https://calendar.example.test/subscribe");
            var feeds = mock(CalendarFeedService.class);
            when(feeds.load(any())).thenReturn(CalendarFeed.available(List.of(
                    timed("race-1@google.com", "Test_Linked Race", RACE_START, RACE_START.plusSeconds(90 * 60)),
                    allDay("deadline@test", "Test_Pick Deadline", LocalDate.parse("2027-01-15")),
                    timed("edge@test", "Test_Month End Race", Instant.parse("2027-01-31T23:30:00Z"),
                            Instant.parse("2027-02-01T01:00:00Z")))));
            var raceLinks = mock(CalendarRaceLinks.class);
            when(raceLinks.resolve(any())).thenReturn(List.of(new RaceLink("race-1@google.com", MATCHDAY_HREF, RACE_START)));
            var generator = new CalendarPageGenerator(feeds, raceLinks, properties, new TemplateWriter(engine, null, properties, null),
                    Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC));
            Path root = Files.createTempDirectory("public-calendar");
            try {
                generator.generate(root, List.of(), null, null, new SiteGeneratorService.GenerationResult());
                return Files.readString(root.resolve("calendar.html"));
            } finally {
                Files.deleteIfExists(root.resolve("calendar.html"));
                Files.deleteIfExists(root);
            }
        }

        private static CalendarOccurrence timed(String uid, String title, Instant start, Instant end) {
            return new CalendarOccurrence(uid, start, end, null, null, false, title, "Test_Track", null);
        }

        private static CalendarOccurrence allDay(String uid, String title, LocalDate date) {
            return new CalendarOccurrence(uid, null, null, date, date.plusDays(1), true, title, null, null);
        }
    }
}
