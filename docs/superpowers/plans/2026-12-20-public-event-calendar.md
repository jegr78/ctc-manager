# Public Event Calendar Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A public `calendar.html` in the generated site that shows the CTC Google Calendar in the visitor's timezone and links match events to their race pages.

**Architecture:** Site generation downloads the public ICS feed, expands it with ical4j into occurrences for a fixed window and renders a static, UTC-labelled list through Thymeleaf. A race whose `calendarEventId` equals the event UID prefix gets a link to its matchday or playoff page. A browser script converts times, picks the next event, marks live events and builds the month view.

**Tech Stack:** Java 25, Spring Boot 4 `RestClient`, ical4j 4.5.1, JSoup safelist, Thymeleaf, vanilla JS, JUnit 5, WireMock, Playwright.

**Spec:** `docs/superpowers/specs/2026-12-20-public-event-calendar-design.md`

**Reference implementation:** `~/Documents/gitlab/clr`, branch `feat/public-calendar`: `src/main/java/de/jegr/clr/calendar/*`, `services/HtmlCalendarGeneratorService.java`, `static/js/clr-website-calendar.js`, `src/test/resources/calendar/*.ics`, `src/test/java/de/jegr/clr/ui/CalendarPageIT.java`. Port its logic. Do not port its JDK `HttpClient`, its Bootstrap markup or its JSoup-template rendering.

## Global Constraints

- Feed default: `https://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics`, env `CTC_SITE_CALENDAR_ICS_URL`.
- Google link default: `https://calendar.google.com/calendar/u/0?cid=Y29tbXVuaXR5dGVhbWN1cEBnbWFpbC5jb20`.
- Default duration `90m`. Download timeout 10 s, size limit 1 MB (1,048,576 bytes).
- Window: from the first day of the month before the generation month (UTC) to the generation instant plus 12 months.
- UIDs of CTC events: `<Race.calendarEventId>@google.com`.
- Use configured URLs verbatim, never re-encode `%40`.
- Every download goes through `OutboundPolicy.requireEnabled()`.
- Code, UI text, comments and commit messages in English. Minimal comments, no phase or task references.
- Every `*IT` carries `@Tag("integration")`, every Playwright test `@Tag("e2e")`. Test names follow `given_when_then` with `// given / // when / // then`.
- No unused imports (Checkstyle). The line coverage gate of 82% stays.
- Branch `feature/public-calendar`. No `git stash`, `checkout`, `reset` or branch switching.
- Bounded local checks only (`./scripts/test-feedback.py unit <Test>`). The complete verification runs in CI.

## Review Focus

1. **Calendar disabled in tests and when unset:** No test context may reach Google. A missing or empty URL, or `enabled=false`, means no page, no navigation link and no warning. Pinned in Task 4.
2. **Event at 23:30 UTC on the last day of a month:** In UTC+9 it belongs to the next local day and month, and the month view must show it there. Pinned in Task 5 (Tokyo case).
3. **Race of a Test season or a season without a REGULAR phase:** It must get no link, even if its UID is in the feed. Pinned in Task 3.
4. **Description with `<script>` or `javascript:` links:** It must render as inert text or safe markup. Pinned in Task 1 (sanitizer) and Task 4 (rendered page).
5. **Feed reachable but returning an HTML error page or HTTP 404:** Generation succeeds, the page shows "Calendar currently unavailable" and the admin sees a warning. Pinned in Task 2 and Task 4.

---

### Task 1: Calendar model and ICS parser

**Files:**
- Modify: `pom.xml` (add `org.mnode.ical4j:ical4j:4.5.1`)
- Create: `src/main/resources/ical4j.properties` (copy CLR's single line)
- Create: `src/main/java/org/ctc/sitegen/calendar/CalendarOccurrence.java`, `CalendarFeed.java`, `CalendarWindow.java`, `CalendarFeedParser.java`, `CalendarDescription.java`
- Create: `src/test/resources/sitegen/calendar/*.ics` (port all CLR fixtures)
- Test: `src/test/java/org/ctc/sitegen/calendar/CalendarFeedParserTest.java`, `CalendarWindowTest.java`, `CalendarDescriptionTest.java`

**Interfaces:**
- Produces:
  - `record CalendarOccurrence(String uid, Instant start, Instant end, LocalDate startDate, LocalDate endDate, boolean allDay, String title, String location, String description)` with `Instant sortKey()`. This is CLR's record plus `uid`. Text fields are null when blank.
  - `record CalendarFeed(List<CalendarOccurrence> occurrences, String failure)` with `static available(List)`, `static unavailable(String reason)` and `boolean isAvailable()`.
  - `record CalendarWindow(Instant from, Instant to)` with `static CalendarWindow around(Instant now)`.
  - `CalendarFeedParser(Duration defaultDuration)` and `List<CalendarOccurrence> parse(InputStream ics, CalendarWindow window) throws IOException, ParserException`. Results are sorted by `sortKey()`.
  - `final class CalendarDescription` with `static String sanitize(String text)`. It returns safe HTML or `""`.

- [ ] **Step 1: Port the CLR parser tests.** Take the CLR cases (UTC, both TZIDs, floating, all-day, RRULE COUNT/UNTIL/INTERVAL/BYDAY, EXDATE, RECURRENCE-ID, cancelled event and occurrence, no end, DURATION, window boundaries, broken event skipped) with the same expected values. Add `givenGoogleEvent_whenParsing_thenOccurrenceKeepsUid`, which asserts `uid` = `"5q1f84k1augpln3hhllubafgs3@google.com"` from `utc.ics`, and `givenRecurringEvent_whenExpanding_thenEveryOccurrenceKeepsTheSeriesUid`.
- [ ] **Step 2: Write `CalendarWindowTest`.** `around(2026-12-20T10:00Z)` gives `from` = `2026-11-01T00:00Z` and `to` = `2027-12-20T10:00Z`. `around(2027-01-05T00:00Z)` gives `from` = `2026-12-01T00:00Z`.
- [ ] **Step 3: Write `CalendarDescriptionTest`.**
  - Plain `"a\nb"` becomes `"a<br>b"`, and `"<https://x.org>"` stays visible text.
  - `<script>alert(1)</script>ok` becomes `"ok"`, and an `<a href="javascript:...">` loses its href.
  - A link gets `rel="noopener noreferrer"` and `target="_blank"`.
  - Blank input and `"<p> </p>"` give `""`.
- [ ] **Step 4: Run.** `./scripts/test-feedback.py unit CalendarFeedParserTest`. Expected: compile failure.
- [ ] **Step 5: Implement.** Port `de.jegr.clr.calendar.CalendarFeedParser` and add the UID to each occurrence. Port CLR's `sanitizeDescription`, with its `HTML_TAG` pattern and safelist, into `CalendarDescription.sanitize`.
- [ ] **Step 6: Run the three test classes.** Expected: PASS.
- [ ] **Step 7: Commit.** `feat(site): parse the public calendar feed`

### Task 2: Feed download

**Files:**
- Modify: `src/main/java/org/ctc/sitegen/SiteProperties.java` (nested `Calendar`)
- Modify: `src/main/resources/application.yml` (`ctc.site.calendar.*`)
- Modify: `pom.xml`, the three `systemPropertyVariables` blocks that already set `app.seed.generate-site` (lines ~333, ~385, ~622): add `<ctc.site.calendar.enabled>false</ctc.site.calendar.enabled>`
- Create: `src/main/java/org/ctc/sitegen/calendar/CalendarFeedService.java`
- Test: `src/test/java/org/ctc/sitegen/calendar/CalendarFeedServiceTest.java`, `src/test/java/org/ctc/sitegen/SitePropertiesCalendarTest.java`

**Interfaces:**
- Consumes: Task 1 types.
- Produces:
  - `SiteProperties.getCalendar()` returns `SiteProperties.Calendar`, a mutable Lombok bean with:
    - `boolean enabled = true`
    - `String icsUrl`
    - `String subscribeUrl`
    - `Duration defaultDuration = Duration.ofMinutes(90)`
    - `boolean isActive()`: `enabled` and a non-blank `icsUrl`
    - `String webcalUrl()`: `icsUrl` with its scheme replaced by `webcal:`, as in CLR
  - `@Service CalendarFeedService(SiteProperties, OutboundPolicy)` with `CalendarFeed load(Instant now)`. It never throws. The failure reason is short and public: "feed download failed (HTTP 404)", "feed download timed out", "feed is larger than 1 MB", "feed could not be read" or "outbound access is disabled".

- [ ] **Step 1: Write `SitePropertiesCalendarTest`.**
  - `isActive()` is false for a null or blank URL and for `enabled=false`.
  - `webcalUrl()` maps `https://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics` to `webcal://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics` (verbatim `%40`).
- [ ] **Step 2: Write `CalendarFeedServiceTest` with WireMock.** Use the URL pattern with `urlPathEqualTo`.
  - 200 with `utc.ics` returns available occurrences.
  - 404 returns unavailable with "HTTP 404".
  - A body of 1,048,577 bytes returns "larger than 1 MB".
  - A fixed delay above the timeout returns "timed out". The timeout is injectable through a package-private constructor, so the test stays fast.
  - An HTML body returns "could not be read".
  - With `OutboundPolicy` disabled, WireMock receives no request.
- [ ] **Step 3: Run.** Expected: FAIL.
- [ ] **Step 4: Implement.**
  - Use `RestClient` over `JdkClientHttpRequestFactory` with connect and read timeouts, without redirects, and with `exchange(..., true)`. The bounded read follows `ImageDownloadClient.fetch`/`readBounded`.
  - Parse with `new CalendarFeedParser(defaultDuration)` and `CalendarWindow.around(now)`.
  - Log failures with `log.warn`.
  - application.yml:
    ```yaml
    ctc:
      site:
        calendar:
          ics-url: ${CTC_SITE_CALENDAR_ICS_URL:https://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics}
          subscribe-url: "https://calendar.google.com/calendar/u/0?cid=Y29tbXVuaXR5dGVhbWN1cEBnbWFpbC5jb20"
          default-duration: 90m
    ```
- [ ] **Step 5: Run both tests.** Expected: PASS.
- [ ] **Step 6: Commit.** `feat(site): download the public calendar feed`

### Task 3: Race links by calendar event ID

**Files:**
- Modify: `src/main/java/org/ctc/domain/repository/RaceRepository.java`
- Create: `src/main/java/org/ctc/sitegen/calendar/CalendarRaceLinks.java`
- Test: `src/test/java/org/ctc/sitegen/calendar/CalendarRaceLinksIT.java` (`@Tag("integration")`, dev context, isolated `Test_`-prefixed fixture per CLAUDE.md, cleaned up after)

**Interfaces:**
- Produces:
  - `RaceRepository.findByCalendarEventIdIsNotNull()`, with an `@EntityGraph` over `matchday.phase.season` and `playoffMatchup.round.playoff.phase.season`.
  - `record RaceLink(String uid, String href, Instant start)`. `href` is relative to the site root.
  - `@Component CalendarRaceLinks(RaceRepository, PlayoffRepository, SiteSlugger)` with `List<RaceLink> resolve(Collection<Season> generatedSeasons)`.
- Rules:
  - The key is `calendarEventId.strip() + "@google.com"`. Blank IDs are skipped.
  - A race with a `playoffMatchup` maps to `season/<slugify(playoff season displayLabel)>/playoff.html#round-<round.roundIndex>`, but only when that season is in `generatedSeasons` and `playoffRepository.findBySeasonId` is present.
  - Any other race maps to `season/<slugify(matchday season displayLabel)>/matchday/<siteSlugger.matchdayFile(matchday)>`, but only when that season is in `generatedSeasons`.
  - Races outside `generatedSeasons` produce no `RaceLink`.

- [ ] **Step 1: Write the IT.**
  - `givenRegularRace_whenResolving_thenLinksItsMatchdayPage` checks the href against the path `MatchdaysPageGenerator` writes, built from `siteSlugger.matchdayFile`.
  - `givenPlayoffRace_whenResolving_thenLinksBracketRound` checks `#round-<index>`.
  - `givenRaceOfSeasonNotGenerated_whenResolving_thenNoLink`.
  - `givenBlankEventId_whenResolving_thenNoLink`.
  - `givenRace_whenResolving_thenStartIsRaceDateTime`.
- [ ] **Step 2: Run.** `./scripts/test-feedback.py` with the IT and `--unit CalendarFeedParserTest`, single fork. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit.** `feat(site): link calendar events to their race pages`

### Task 4: Calendar page, navigation and generation

**Files:**
- Create: `src/main/java/org/ctc/sitegen/CalendarPageGenerator.java`
- Create: `src/main/java/org/ctc/sitegen/model/CalendarPageView.java` (nested records below)
- Create: `src/main/resources/templates/site/calendar.html`
- Modify: `src/main/resources/templates/site/layout.html` (Calendar link after "Current season", same pattern as Teams, `currentPage == 'calendar'`, `th:if="${calendarEnabled}"`)
- Modify: `src/main/java/org/ctc/sitegen/TemplateWriter.java` (set `calendarEnabled` from `properties.getCalendar().isActive()`, false when `properties` is null)
- Modify: `src/main/java/org/ctc/sitegen/SiteGeneratorService.java` (`generateInto`: collect the seasons the loop generates, then call the generator after the season loop)
- Test: `src/test/java/org/ctc/sitegen/CalendarPageGeneratorTest.java`, `TemplateWriterTest.java` (extend)

**Interfaces:**
- Consumes: `CalendarFeedService.load`, `CalendarRaceLinks.resolve`, `CalendarDescription.sanitize`, `CalendarWindow`.
- Produces:
  - `record CalendarPageView(boolean available, String webcalUrl, String googleUrl, String generatedAt, List<Month> months)`
  - `record Month(String label, List<Event> events)`
  - `record Event(boolean allDay, String start, String end, String utcText, String title, String href, String location, String descriptionHtml)`
  - `@Component CalendarPageGenerator(CalendarFeedService, CalendarRaceLinks, SiteProperties, TemplateWriter, Clock)` with `void generate(Path outRoot, Collection<Season> generatedSeasons, String activeSeasonSlug, String activeSeasonName, GenerationResult result) throws IOException`. Use the existing `Clock` bean (`DiscordConfig.systemClock`).
- Behavior:
  - Inactive calendar: no file, no warning, no feed call.
  - Unavailable feed: the page has only the unavailable text and both subscribe links, plus the warning `"Calendar feed unavailable: <reason>"`.
  - Available feed: if any `RaceLink` with `start` inside the window has a UID missing from the feed, add the warning `"<n> races with a calendar event are missing from the public calendar feed"`.
  - `utcText` uses `EEE d MMM yyyy, HH:mm 'UTC'`, or `EEE d MMM yyyy` for all-day events, with `Locale.ENGLISH`. Months use `MMMM yyyy` and group by UTC month.
  - An empty title becomes "Untitled event".
  - `href` is relative to the page (`rootPath + '/' + link`, built in the template from `rootPath`).
- Template (`site/calendar.html`, `layout.html` decorator like the other pages):
  - Element IDs as in CLR: `calendar-timezone`, `calendar-unavailable`, `calendar-next`, `calendar-upcoming`, `calendar-empty`, `calendar-month-prev`, `calendar-month-title`, `calendar-month-next`, `calendar-month`, `calendar-events`, `calendar-subscribe`, `calendar-google`.
  - Each event is `<article class="calendar-event">` with `data-start`/`data-end` or `data-all-day`/`data-start-date`/`data-end-date`, `<time datetime>`, the title as `<a class="detail-link">` when `href` is set, location, and `<details>` only when `descriptionHtml` is non-empty (`th:utext`, already sanitized).
  - The page references `assetsPath + '/js/calendar.js'` with `defer`.
  - The text "Calendar as of <generatedAt>" uses the format `d MMM yyyy, HH:mm 'UTC'`.

- [ ] **Step 1: Write `CalendarPageGeneratorTest`.** Mocks for the feed service and the links, a real `TemplateWriter`, JSoup assertions, and a fixed `Clock` at `2026-12-20T10:00:00Z`.
  - `givenFeedWithRaceEvent_whenGenerating_thenTitleLinksRacePage`: the href ends with `season/s1/matchday/md-1.html`.
  - `givenManualEvent_whenGenerating_thenTitleHasNoLink`.
  - `givenTimedAndAllDayEvents_whenGenerating_thenDataAttributesAndUtcTextAreWritten`: for example `data-start="2027-01-08T20:30:00Z"` and the text `Fri 8 Jan 2027, 20:30 UTC`.
  - `givenEventsInTwoMonths_whenGenerating_thenGroupedByUtcMonth`.
  - `givenScriptDescription_whenGenerating_thenNoScriptElementInPage`.
  - `givenUnavailableFeed_whenGenerating_thenUnavailablePageAndWarning`: no `#calendar-events`, both subscribe links present, `result.getWarnings()` contains `"Calendar feed unavailable: feed download failed (HTTP 404)"`.
  - `givenLinkedRaceMissingFromFeed_whenGenerating_thenWarningCountsIt`: one race in the window is missing from the feed, one race outside the window is missing too, and the expected count is 1.
  - `givenCalendarInactive_whenGenerating_thenNoFileAndNoFeedCall`.
  - `givenSubscribeLinks_whenGenerating_thenWebcalAndGoogleHrefsAreVerbatim`.
- [ ] **Step 2: Extend `TemplateWriterTest`.**
  - `givenActiveCalendar_whenWritingPage_thenNavigationLinksCalendar`.
  - `givenInactiveCalendar_whenWritingPage_thenNoCalendarLink`.
  - `givenCalendarPage_whenWriting_thenCalendarLinkIsCurrent` (`aria-current="page"`).
- [ ] **Step 3: Run.** Expected: FAIL.
- [ ] **Step 4: Implement.** Wire it into `generateInto`. The generator joins the generation's read-only transaction, so it must not throw for a feed failure. `CalendarFeedService` already converts failures into a reason.
- [ ] **Step 5: Run.** Run the two test classes plus `SiteGeneratorPublishTest` and `MatchdaysPageGeneratorTest`. Expected: PASS. Tests have the calendar disabled, so existing generated-HTML snapshots stay unchanged. If a snapshot changes anyway, investigate before refreshing it.
- [ ] **Step 6: Commit.** `feat(site): generate the public calendar page`

### Task 5: Browser script, styles, end-to-end check and docs

**Files:**
- Create: `src/main/resources/static/site/js/calendar.js` (port of `clr-website-calendar.js`)
- Modify: `src/main/resources/static/site/css/style.css` (calendar section, existing public tokens: black, white and grey surfaces, neutral selection states, yellow only for the event header accent)
- Create: `src/test/java/org/ctc/e2e/PublicCalendarE2ETest.java` (`@Tag("e2e")`, fixture controller pattern of `PublicNavigationE2ETest`)
- Modify: `.claude/rules/site.md`, `README.md`
- Wiki: an entry for the public calendar page and its `ctc.site.calendar.*` settings, written in the GitHub Wiki after merge (note it in the PR body)

**Interfaces:**
- Consumes: the DOM contract from Task 4 (IDs, `data-*`, `.calendar-event`, title `<a>`).
- Script behavior as in CLR:
  - Local formatting through `Intl.DateTimeFormat`. The zone is shown in `#calendar-timezone`.
  - Ended events are hidden from the next-event card and the upcoming list (first 10). The month grid keeps them styled `.is-past`. Running events get "Live". The next event gets a countdown.
  - Days are assigned by local date. Multi-day events show on every day.
  - Updates run every 60 s and on `visibilitychange`.
  - Month navigation stays inside the exported months. Selecting a day lists its events.
  - Links are cloned from the static list's `<a>` through DOM APIs, never `innerHTML` with event text.

- [ ] **Step 1: Write the E2E test.** The fixture renders `site/calendar.html` through `CalendarPageGenerator` from a stub feed, either WireMock or a mocked `CalendarFeedService` bean with occurrences built in the test. It includes a linked race event and serves the site assets. Test cases:
  - `givenLosAngelesBrowser_whenOpeningCalendar_thenTimesAreLocalAndZoneIsNamed`: `timezoneId` `America/Los_Angeles`, clock fixed with `page.clock().setFixedTime`, the event `2027-01-08T20:30:00Z` shows 12:30 and the zone text contains `America/Los_Angeles`.
  - `givenTokyoBrowser_whenEventAt2330UtcOnMonthEnd_thenItSitsOnNextLocalDay`: event `2027-01-31T23:30:00Z`, the grid shows it on 1 February.
  - `givenClockDuringEvent_whenOpening_thenEventIsLive`.
  - `givenClockAfterEvent_whenOpening_thenEventMissingFromUpcomingButPastInGrid`.
  - `givenLinkedRaceEvent_whenClickingTitle_thenMatchdayPageOpens` (fixture serves a stub matchday page at that path).
  - `givenNoJavascript_whenOpening_thenUtcListIsReadable`.
  - Desktop 1440 and mobile 390 without horizontal scroll, screenshots under `target/failsafe-reports/public-calendar/`.
- [ ] **Step 2: Run the E2E test alone with the helper.** Expected: FAIL.
- [ ] **Step 3: Port the script and add the CSS.**
- [ ] **Step 4: Run.** Expected: PASS. Inspect the screenshots and check them visually with `playwright-cli` on the dev server (`./scripts/app.sh start dev`, generate the site, open `calendar.html` at desktop and mobile width). Screenshots go to `.screenshots/`.
- [ ] **Step 5: Docs.** Add a `site.md` bullet with:
  - the feed source and `ctc.site.calendar.*`
  - the window
  - links by `calendarEventId + "@google.com"`, only for generated seasons, playoff races to `playoff.html#round-N`
  - warnings for an unavailable feed and for missing race events
  - disabled in tests through `ctc.site.calendar.enabled=false`

  README: one line under the public website features.
- [ ] **Step 6: Commit.** `feat(site): show the calendar in the visitor's timezone`

## After the tasks

- Self-review with `superpowers:code-reviewer`, push, open the PR with `--assignee jegr78`, and let the complete CI aggregate decide. No local full build.
- After merge, generate the site once on a real instance. A warning "races with a calendar event are missing" means the UID assumption is wrong and must be followed up before publishing.
