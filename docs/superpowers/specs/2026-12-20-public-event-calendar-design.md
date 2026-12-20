# Public event calendar design

## Intent

CTC keeps its events in the public Google Calendar "CTC" (`communityteamcup@gmail.com`).
Match events are created there by the CTC Manager itself (`RaceCalendarService` →
`GoogleCalendarService`); everything that is not a match (pick deadlines, sign-up deadlines,
"Match Day N Races" blocks, all-star events) is entered by hand in Google Calendar and stays
that way. Visitors of the generated website should see when the next races take place, plan
the season and jump from a match event to its matchday page. The page follows the existing
public site design; a Google iframe embed is not wanted.

The feature mirrors the public calendar built for CLR (`gitlab/clr`, branch
`feat/public-calendar`, spec `docs/superpowers/specs/2026-12-20-public-event-calendar-design.md`
there). Differences are named below.

## Goals

- A public `calendar.html` at the site root, linked as "Calendar" in the main navigation of
  every public page.
- The next event prominently, a list of upcoming events and a month view for season planning.
- Times shown in the visitor's browser timezone, with that timezone named on the page.
- The page knows the current time: past events disappear from the next-event card and the
  upcoming list, the next event shows a countdown, a running event is marked live. The state
  refreshes every minute without reloading.
- Match events link to the public page of their race (difference to CLR).
- Subscribe links so visitors can keep the calendar in their own calendar app.

## Non-goals

- Live data from Google at page view time. The page shows the state of the last site
  generation.
- Links for manually entered events. They carry no CTC reference and get none.
- Deriving links, teams or matchdays from event titles.
- Writing to Google Calendar, changing `RaceCalendarService`, or editing events from the admin
  UI. Google Calendar stays the only source of the page's events.
- Rendering race times from the CTC database. The page shows what the calendar says, so it
  matches what subscribers see.

## Anti-goals

- A failing Google feed blocking site generation or publication.
- A timezone error that shifts an event to the wrong time or day for visitors outside Europe.
- A link to a page that the generated site does not contain (unpublished or Test season).
- Assumptions about the content of event descriptions.

## Approaches

1. **Feed as the only source, links through the stored event ID (chosen).** The generator
   reads the public ICS feed. An event whose UID is `<calendarEventId>@google.com` of a race
   in a published season links to that race's page. The page equals the subscribable
   calendar, and the existing match workflow already provides the link.
2. Mixed source: races from the CTC database, only the other events from the feed. Race times
   always match the matchday pages, but the page differs from the subscribed calendar and
   needs two sources plus deduplication.
3. Matching events to races by title. Rejected: titles are free text and ambiguous.

The user chose approach 1 and confirmed that matches always get their calendar event through
the CTC Manager, while manual events stay necessary for everything not tied to a match.

## Constraints

- Feed: `https://calendar.google.com/calendar/ical/communityteamcup%40gmail.com/public/basic.ics`.
  Public, about 100 KB, no CORS headers, so browsers cannot read it directly.
- Observed on 2026-12-20: 236 events, `X-WR-TIMEZONE:Europe/London`, 226 `DTSTART` in UTC
  (`...Z`), 10 all-day (`VALUE=DATE`), one event without `DTEND`, 49 with `DESCRIPTION`, no
  `RRULE`, `RECURRENCE-ID` or `EXDATE`. UIDs have the form `<id>@google.com`. Recurrence,
  overrides, `TZID` times and cancellations do not occur today but must be handled, since
  anyone can add them in Google.
- Events created by `GoogleCalendarService` carry only `SUMMARY`, start and end, with
  `TIME_ZONE` Europe/London; the feed exports them in UTC.
- `Race.calendarEventId` stores the Google event ID. A race belongs to a `Matchday` and
  either a `Match` or a `PlayoffMatchup`.
- Generation runs in `SiteGeneratorService.generate`, one read-only transaction under the
  in-process and file generation locks, writes into a staging directory and captures an
  immutable publication snapshot. Warnings travel through `GenerationResult.addWarning`.
- Every outbound call obeys `OutboundPolicy`; `recovery-check` forces it off.
- Matchday page names come only from `SiteSlugger.matchdayFile`. Only seasons the run
  generates (production seasons with a REGULAR phase, Test seasons only with
  `ctc.site.include-test-seasons`) have pages.
- The Pages publication accepts a fixed set of file extensions; the page must not need an
  `.ics` file in the output.
- Tests never call Google.
- Public pages stay readable without JavaScript.

## Design

### Configuration

Under `ctc.site.calendar` in `SiteProperties` (or a nested properties class):

- `ics-url`, env `CTC_SITE_CALENDAR_ICS_URL`, default the feed URL above. Empty disables the
  calendar: no page, no navigation link, no warning.
- `subscribe-url`, default
  `https://calendar.google.com/calendar/u/0?cid=Y29tbXVuaXR5dGVhbWN1cEBnbWFpbC5jb20`
  ("Add to Google Calendar").
- `default-duration`, default `90m`, for a timed event without `DTEND` and `DURATION`.
- "Subscribe" uses `ics-url` with the `webcal://` scheme.
- URLs are used verbatim (CLR fixed a bug where they were re-encoded).
- Test configuration points `ics-url` at a local stub.

### Fetching and parsing

Same as CLR. A client downloads the feed through Spring `RestClient` with about 10 s timeout
and a 1 MB limit, after `OutboundPolicy.requireEnabled()`. A parser based on ical4j 4.x (the
version CLR uses) turns it into occurrences within the window:

- Recurring events expand; `EXDATE` removes occurrences; a `RECURRENCE-ID` override replaces
  the matching occurrence; cancelled events and occurrences are dropped. An event that fails
  to expand is skipped and logged, not the whole feed.
- Timed events become `Instant` start and end: UTC directly, `TZID` through zone rules,
  floating times through `X-WR-TIMEZONE`.
- All-day events keep `LocalDate` start and exclusive end.
- End from `DTEND`, else `DURATION`, else `default-duration` (timed) or one day (all-day).
- An `EXDATE` with `VALUE=DATE` on a timed event removes the occurrence on that date in the
  event's own zone.
- An event whose `RRULE` repeats secondly, minutely or hourly, or that has an `EXRULE`, is
  skipped and logged with its UID. Duplicate `RRULE` lines count once.
- A feed keeps at most 2,000 occurrences, the earliest by start. The expansion of one event is
  bounded: all its `RRULE`s together yield at most 2,001 starts, plus one per distinct
  `EXDATE` or override between the window start (minus the event's length) and the feed end,
  at most 2,000 more. Once the cap is reached, later events expand only up to the last kept
  start.
- When an event stops expanding early and would still have starts after that point, the
  whole feed is cut there, so the result is a start-ordered prefix that does not depend on
  the order of events in the feed. An event whose remaining starts are all excluded causes no
  cut.
- When occurrences are lost, the parser logs one warning and returns a notice. Generation adds
  it as "Calendar feed truncated: more than 2000 occurrences, keeping the earliest" or
  "Calendar feed truncated: event(s) <uids> stopped expanding early; nothing from <instant>
  on is shown", because CTC admins see generation warnings, not logs.

Each occurrence carries start, end, all-day flag, UID, title, location and description; text
fields are optional, an empty title renders as "Untitled event". The `URL` property is
ignored.

The parser and client port from CLR (`de.jegr.clr.calendar.*`) into a new
`org.ctc.sitegen.calendar` package, adapted to CTC conventions.

### Window

From the first day of the month before the generation month up to 12 months after the
generation date, in UTC.

### Race links

Before rendering, the generator builds a map from UID to link target:

- For each race with a non-blank `calendarEventId` in a season this run generates, key
  `calendarEventId + "@google.com"`.
- Regular race: the matchday detail page,
  `season/<seasonSlug>/matchday/<SiteSlugger.matchdayFile(...)>`, the same path the matchday
  index links.
- Playoff race: the season's bracket page `season/<playoffSeasonSlug>/playoff.html` with the
  round anchor `#round-<roundIndex>`, consistent with "playoff matchdays lead to the bracket".
- No race or a race in a season without pages: no link.

Google exports an event created through the Calendar API with the UID `<event id>@google.com`,
and the feed shows only UIDs of that form. Because nothing in CTC checks that assumption
against the real feed, generation adds a warning when races in generated seasons whose start
lies inside the window have a `calendarEventId` that matches no UID in the feed, naming
their count (builder's call, added after review). When the parser truncated the feed, only races
that start before the end of the shown range count. A wrong UID assumption then shows on the
first generation instead of silently producing a page without links.

Every occurrence of an event (including expanded ones) uses the event's UID, so a link applies
to all its occurrences. The title links in the next-event card, the upcoming list and the
month view's day list. Links are relative to the page (`rootPath`), as elsewhere on the site.

### Description

Sanitized with a JSoup safelist as in CLR: plain text line breaks become `<br>`, HTML keeps
allowed markup (text, line breaks, paragraphs, lists, bold, italic, underline, links with
`rel="noopener noreferrer"` and `target="_blank"`). Nothing is parsed out. An empty
description renders no details toggle.

### Page structure

`templates/site/calendar.html` using `site/layout.html` (shared head, navigation, footer,
share bar). Written by a new `CalendarPageGenerator` called from `generateInto`.

```
CALENDAR                          Times in Europe/Berlin (your timezone)
┌ NEXT EVENT ───────────────────────────────────────────┐
│ MD5 - GXR vs. DTR  →                Fri 19 Jun, 20:00 │
│                                     starts in 1d 03h  │
└───────────────────────────────────────────────────────┘
Upcoming: next 10 events (date · time · title [linked] · location · details ▸)
[ Subscribe to calendar ]  [ Add to Google Calendar ]
◀ June 2027 ▶   month grid, events per local day
Calendar as of: <generation timestamp>
```

The generator writes every occurrence into a static list grouped by month (UTC), each entry
with `data-start`/`data-end` (ISO instants, or ISO dates plus `data-all-day`), a `<time
datetime>` element and the optional link. Server-rendered text shows UTC with a visible "UTC"
label. This list is the no-JavaScript view.

Navigation: "Calendar" in the main navigation after "Current season", with `aria-current` on the
page itself, also in the mobile details menu. It appears only when the calendar is enabled.

### Browser script

`static/site/js/calendar.js`, copied like the other site scripts. Behaviour as in CLR:

- formats timed events with `Intl.DateTimeFormat` in the browser's timezone and names the
  zone; all-day events as dates without conversion;
- names the year in the next-event card and the upcoming list when an event's local year
  differs from the current local year;
- hides ended events from the next-event card and the upcoming list; the month grid keeps
  them styled as past; marks running events "Live"; the first future event gets a countdown;
- assigns events to days of the month grid by local date; multi-day events appear on every
  day they cover;
- re-evaluates every minute and on `visibilitychange`;
- month navigation within the exported window, starting at the current local month; selecting
  a day lists its events;
- "No upcoming events" when nothing is left in the future.

Links are built from the data in the static list via DOM APIs, never by interpolating text
into HTML.

The script re-evaluates every minute and when the tab becomes visible again. Each day button's
label names the titles of its events. When the local date moves into a new month while the
page is open, the grid follows it if it showed the old current month; if a grid day had focus
or the old today was selected, the new today is selected and, with grid focus, focused. A
selection in another month stays as it is.

### Feed failure

Download failure, timeout, size limit, parse error or disabled `OutboundPolicy`: generation
continues. `calendar.html` is still written with "Calendar currently unavailable" and both
subscribe links, and `GenerationResult` carries a warning naming the reason.
`SiteGeneratorController` already shows warnings as a flash message on the generate page, so
that view needs no change. The failure is logged. An empty valid feed is
not a failure.

### Tests

- Parser unit tests with ICS fixtures under `src/test/resources/sitegen/calendar/`: UTC,
  TZID, floating, all-day, `RRULE` with `COUNT`/`UNTIL`/`INTERVAL`/`BYDAY`, `EXDATE`,
  `RECURRENCE-ID`, cancelled event and occurrence, missing end, `DURATION`, window
  boundaries, broken event, description sanitizing including script tags.
- Client test against WireMock: success, timeout, oversize, HTTP error, `OutboundPolicy` off.
- Link mapping: regular race, playoff race with round anchor, race in an unpublished or Test
  season, unknown UID, blank `calendarEventId`.
- Generator test for page content, `data-*` attributes, links, the failure page and the
  navigation link on public pages; existing generated HTML snapshots refreshed.
- `SiteGeneratorFixtureIsolationIT` scenarios stay intact; the calendar must not call the
  network there (stub or disabled URL).
- Playwright E2E (`@Tag("e2e")`) against a stub feed with fixed clock and browser timezones
  (e.g. `America/Los_Angeles`, `Asia/Tokyo`), desktop and mobile: formatted times, day
  assignment, next-event card, live marker, hidden past events, a working matchday link.

### Documentation

`.claude/rules/site.md` gets a calendar entry (source, links by event ID, window, failure
behaviour). README and the wiki mention the public calendar and the `ctc.site.calendar.*`
settings.

## Calls made after the builder check

- "Calendar as of" shows the generation time. Snapshots are not expected to be byte-identical
  across generations; the feed content changes between them anyway.
- ical4j is a new dependency in `pom.xml` and must pass SpotBugs, CodeQL and Renovate.
- One stub feed serves the ITs and the E2E test.

## Left to the builder

- Whether the feed is fetched before or inside the generation transaction. Before is
  preferred, so no HTTP call holds the read-only transaction open; the YouTube scrape today
  runs inside it.
- Exact visual design within the public site's tokens (black, white, grey surfaces, yellow
  only for branding and event headers, neutral selection states).
- Countdown format.
- How much of the CLR code is ported verbatim versus rewritten.
