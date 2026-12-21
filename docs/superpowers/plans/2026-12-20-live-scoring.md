# Live Scoring Implementation Plan (CTC Manager part)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One live state per leg, fed by racecast telemetry and manual admin entry, read by a public live page, the racecast `live-score` widget and the results editor.

**Architecture:** A new package `org.ctc.live` holds the stored manual entries (V55), the in-memory telemetry, a pure position resolver and a read service that scores through `ScoringService.provisionalLegTotals`/`legTotals`. `RacecastLiveService` feeds telemetry in and answers from the read service. Admin pages live in `org.ctc.admin`, the public page under `/live/**` with its own stateless security chain, published on the Box through Tailscale Funnel port 443, path `/live`.

**Tech Stack:** Java 25, Spring Boot 4.2, Spring Security, JPA/Flyway (H2 + MariaDB), Thymeleaf, plain JS, JUnit 5/AssertJ, Playwright E2E.

**Spec:** `docs/superpowers/specs/2026-12-20-live-scoring-design.md`

## Global Constraints

- Positions are 1..12, unique per leg and kind (race, qualifying), matching `RaceService.saveResults` ("Result positions must be between 1 and 12").
- The live path never calls `aggregateMatchScores` and never writes `RaceResult`, lineups or standings.
- Telemetry counts as stale 30 s after the leg's last live call (racecast `HOLD_S`).
- Exactly one fastest lap per leg; a manual flag wins over telemetry.
- Public page polls every 5 s; drivers shown by PSN ID; nothing else public beyond the site's data and the share token.
- `/admin/**` and `/racecast/**` stay off the Funnel; only `/live/**` is permitted anonymously.
- New tables live outside `org.ctc.domain.model`/`org.ctc.discord.model` so backups leave them out; race id without a foreign key, like `racecast_result_drafts`.
- Flyway: new file `V55__live_scoring.sql`, never edit older migrations; H2 + MariaDB compatible, CASE membership checks for enums.
- Tests: Given-When-Then names, `@Tag("integration")` on `*IT`, `@Tag("e2e")` in `org.ctc.e2e`, Test-prefixed fixtures via `TestHelper.createFullSeasonFixture`. Focused runs with `./scripts/test-feedback.py`; full verification in CI.
- No comment pollution; one-line WHY comments only.
- Controllers thin, form DTOs for POST, no logic in templates, no inline styles on buttons.

## Review Focus

1. **Current racecast without `game_pos`:** an old racecast sends only `pos`. Expected: the widget keeps working as today, using `pos` as the game position for rows not marked `no_sender`. Test in Task 4.
2. **Two admins or two tabs save at once:** expected: the second save with a stale revision is rejected with a message, nothing overwritten. Test in Task 2.
3. **Telemetry claims a position a manual driver entered:** expected: the manual driver moves to the next gap and the admin page shows "P3 → P4". Test in Task 1.
4. **Public token for a pairing whose legs are all saved, or a revoked token:** expected: final scores without "Provisional"; a revoked or unknown token answers 404 and reveals nothing. Tests in Task 6.
5. **Results saved while live state exists:** expected: live state deleted in the same transaction; a rolled-back save keeps it. Test in Task 2.

---

### Task 1: Position resolver

**Files:**
- Create: `src/main/java/org/ctc/live/LivePositionResolver.java`
- Test: `src/test/java/org/ctc/live/LivePositionResolverTest.java`

**Interfaces:**
- Produces:
  - `enum LiveMode { TELEMETRY, MANUAL }` (file `src/main/java/org/ctc/live/LiveMode.java`)
  - `enum LiveSource { TELEMETRY, NO_SENDER, MANUAL }`
  - `record Placed(UUID driverId, Integer position, Integer entered, LiveSource source)`; `position` null when unplaced; `entered` the manual value or null.
  - `record Resolution(List<Placed> rows, List<String> warnings)`; rows sorted by position, unplaced last.
  - `static Resolution resolve(LiveMode mode, List<UUID> drivers, Map<UUID, Integer> telemetry, Map<UUID, Integer> manual)`

Rules (pure function, no Spring):
- `MANUAL`: every driver takes its manual value; no value means unplaced.
- `TELEMETRY`: drivers in `telemetry` take that position (`TELEMETRY`). The others (`NO_SENDER`) are sorted by entered value (unentered last, then by input order). Gaps are the positions 1..`drivers.size()` not taken by telemetry, ascending. Entered drivers take gaps in order. Unentered drivers stay unplaced unless exactly one driver lacks telemetry, which then takes the single gap.
- Warning `"%d gaps for %d drivers without sender"` when gap count differs from no-sender count. Warning `"Telemetry position %d is outside 1..%d"` for out-of-range telemetry; such a driver is treated as without sender.

- [ ] **Step 1: Write the failing tests**

```java
@Test void givenTelemetryGapsMatchingEntries_whenResolving_thenEnteredPositionsHold()
// telemetry A1=1,B2=2,A2=4,B3=5,A4=7 ; manual B1=3,A3=6 ; 7 drivers
// then B1 position 3 entered 3 NO_SENDER, A3 position 6 entered 6, warnings empty

@Test void givenTelemetryTakesEnteredPosition_whenResolving_thenNoSenderDriverMovesToNextGap()
// telemetry A1=1,B2=2,A2=3,B3=5,A4=7 ; manual B1=3,A3=6
// then B1 position 4 entered 3 ; A3 position 6

@Test void givenOneDriverWithoutSenderAndNoEntry_whenResolving_thenDriverTakesTheOnlyGap()

@Test void givenTwoUnenteredDriversWithoutSender_whenResolving_thenBothStayUnplaced()

@Test void givenManualMode_whenResolving_thenTelemetryIsIgnored()

@Test void givenGapCountDiffersFromMissingDrivers_whenResolving_thenWarningNamesBothCounts()
// assertThat(warnings).containsExactly("2 gaps for 1 drivers without sender")
```

- [ ] **Step 2: Run, expect compile failure**

Run: `./scripts/test-feedback.py unit LivePositionResolverTest`
Expected: FAIL, `LivePositionResolver` missing.

- [ ] **Step 3: Implement `LivePositionResolver.resolve` and the enums/records**

- [ ] **Step 4: Run, expect PASS**

Run: `./scripts/test-feedback.py unit LivePositionResolverTest`

- [ ] **Step 5: Commit** `feat(live): resolve leg positions from telemetry and manual entries`

---

### Task 2: Stored manual entries and entry service

**Files:**
- Create: `src/main/resources/db/migration/V55__live_scoring.sql`
- Create: `src/main/java/org/ctc/live/model/LiveLegState.java`, `LiveLegEntry.java`, `LiveShareToken.java`
- Create: `src/main/java/org/ctc/live/repository/LiveLegStateRepository.java`, `LiveShareTokenRepository.java`
- Create: `src/main/java/org/ctc/live/LiveEntryService.java`
- Create: `src/main/java/org/ctc/domain/event/RaceResultsSavedEvent.java` (or the package where `MatchScheduleFieldsChangedEvent` lives)
- Modify: `src/main/java/org/ctc/domain/service/RaceService.java` (`saveResults`: publish the event after `aggregateMatchScores`/`recomputeMatchScoresFromAllLegs`)
- Test: `src/test/java/org/ctc/live/LiveEntryServiceIT.java`

Schema (V55):
- `live_leg_states(id UUID PK, race_id UUID NOT NULL UNIQUE, mode VARCHAR(16) NOT NULL CHECK (CASE WHEN mode IN ('TELEMETRY','MANUAL') THEN 1 ELSE 0 END = 1), revision INT NOT NULL, updated_at TIMESTAMP NOT NULL)`
- `live_leg_entries(id UUID PK, state_id UUID NOT NULL FK → live_leg_states ON DELETE CASCADE, driver_id UUID NOT NULL, race_position INT NULL, quali_position INT NULL, fastest_lap BOOLEAN NOT NULL, UNIQUE(state_id, driver_id))`
- `live_share_tokens(id UUID PK, reference VARCHAR(64) NOT NULL, token VARCHAR(64) NOT NULL UNIQUE, created_at TIMESTAMP NOT NULL, revoked_at TIMESTAMP NULL)`. The token is stored as is, because the admin page shows the link again; it grants read access to public data only.

**Interfaces:**
- Consumes: `LiveMode` (Task 1).
- Produces:
  - `record LiveEntryRow(UUID driverId, Integer racePosition, Integer qualiPosition, boolean fastestLap)`
  - `LiveEntryService.save(UUID raceId, int expectedRevision, LiveMode mode, List<LiveEntryRow> rows) -> int` new revision; first save expects revision 0.
  - `LiveEntryService.stored(UUID raceId) -> Optional<StoredLive>` with `record StoredLive(LiveMode mode, int revision, Instant updatedAt, Map<UUID, LiveEntryRow> rows)`
  - `LiveEntryService.clear(UUID raceId)`
  - `@EventListener void onResultsSaved(RaceResultsSavedEvent event)` deletes the state in the saving transaction.
  - `record RaceResultsSavedEvent(UUID raceId)`

Validation (throw `ValidationException`): positions 1..12; race positions unique; qualifying positions unique; at most one fastest lap; driver ids must belong to the leg's candidates (RaceLineup of the leg; for a team without lineup rows, its season drivers, as in `ScoringService.isDriverInTeam`). Revision mismatch throws `ValidationException("The live positions changed meanwhile. Reload and enter them again.")`. Lock the state row (`@Lock(PESSIMISTIC_WRITE)` finder) before comparing.

- [ ] **Step 1: Write the failing ITs** (`@SpringBootTest @ActiveProfiles("dev") @Tag("integration") @Transactional`, fixture prefix `Test_Live`)

```java
givenNoState_whenSavingRevisionZero_thenRevisionOneIsStored()
givenStaleRevision_whenSaving_thenRejectedAndStoredRowsUnchanged()
givenDuplicateRacePosition_whenSaving_thenRejected()        // message "Race positions must be unique"
givenPositionThirteen_whenSaving_thenRejected()             // "Positions must be between 1 and 12"
givenTwoFastestLaps_whenSaving_thenRejected()               // "Only one driver can hold the fastest lap"
givenDriverOutsideLeg_whenSaving_thenRejected()
givenLiveState_whenResultsSaved_thenLiveStateDeleted()      // via RaceService.saveResults
givenInvalidMode_whenInsertedFromNewConnection_thenCheckConstraintRejects()  // per CLAUDE.md classification rule
```

- [ ] **Step 2: Run, expect FAIL**

Run: `./scripts/test-feedback.py integration LiveEntryServiceIT --unit LivePositionResolverTest`

- [ ] **Step 3: Migration, entities, repositories, `LiveEntryService`, event publish in `RaceService.saveResults`**

- [ ] **Step 4: Run, expect PASS** (same command)

- [ ] **Step 5: Commit** `feat(live): store manual live positions per leg`

---

### Task 3: Telemetry memory and live read service

**Files:**
- Create: `src/main/java/org/ctc/live/LiveTelemetryMemory.java`
- Create: `src/main/java/org/ctc/live/LiveScoreService.java`
- Test: `src/test/java/org/ctc/live/LiveTelemetryMemoryTest.java`, `src/test/java/org/ctc/live/LiveScoreServiceIT.java`

**Interfaces:**
- Consumes: `LivePositionResolver` (Task 1), `LiveEntryService.stored` (Task 2), `RacecastQualifyingMemory.positions`, `ScoringService.provisionalLegTotals`, `ScoringService.legTotals`, `RacecastEventService.pairing`.
- Produces:
  - `LiveTelemetryMemory.remember(UUID raceId, Map<UUID, Integer> gamePositions, Set<UUID> withoutSender, UUID fastestDriver)`; `snapshot(UUID raceId) -> Optional<Telemetry>`; `record Telemetry(Map<UUID,Integer> positions, Set<UUID> withoutSender, UUID fastestDriver, Instant at, boolean stale)`. Retention 6 h and capacity 256 like `RacecastQualifyingMemory`; `stale` when `at` is older than 30 s.
  - `LiveScoreService.leg(UUID raceId) -> LegView`
  - `record LegView(UUID raceId, LiveMode mode, int revision, Instant updatedAt, Telemetry telemetry, List<Row> rows, List<String> warnings, int[] legPoints, boolean saved)`; `record Row(UUID driverId, String psnId, UUID teamId, String teamShortName, Integer position, Integer entered, LiveSource source, Integer qualiPosition, boolean fastestLap, int points)`
  - `LiveScoreService.board(RacecastReference reference) -> Optional<Board>`; `record Board(String title, Side first, Side second, List<LegView> legs, UUID currentLeg, int[] total, boolean allSaved)`. Current leg: the leg with the latest `updatedAt` or telemetry `at`; without either, the first unsaved leg.

Behaviour: a leg with stored results is `saved=true`, its points from `legTotals(List.of(leg), first, lineups)`, rows from `RaceResult`. Otherwise rows come from the resolver (race) and the resolver again for qualifying (telemetry input: `RacecastQualifyingMemory` positions; manual: `qualiPosition`). Fastest lap: manual flag if any, else telemetry `fastestDriver`. Points per row from `provisionalLegTotals` on transient `RaceResult`s of placed drivers only; unplaced rows score 0. Mode defaults to `TELEMETRY` when nothing is stored. Telemetry `withoutSender` drivers count as without sender even if they carry a position.

- [ ] **Step 1: Write the failing tests**

```java
// LiveTelemetryMemoryTest (fixed Clock)
givenSnapshotOlderThan30Seconds_whenReading_thenMarkedStale()
givenNewSnapshot_whenRemembering_thenReplacesPrevious()

// LiveScoreServiceIT (prefix Test_LiveScore, two legs)
givenTelemetryAndOneManualDriver_whenReadingLeg_thenPointsEqualProvisionalLegTotals()
givenManualFastestLapAndTelemetryFastest_whenReadingLeg_thenManualHolderGetsFastestLap()
givenFirstLegSaved_whenReadingBoard_thenFirstLegSavedAndTotalAddsLivePoints()
givenNoStateAndNoTelemetry_whenReadingBoard_thenCurrentLegIsFirstUnsaved()
givenLiveRead_whenFinished_thenNoRaceResultWritten()   // results repository count unchanged
```

- [ ] **Step 2: Run, expect FAIL**

Run: `./scripts/test-feedback.py integration LiveScoreServiceIT --unit LiveTelemetryMemoryTest`

- [ ] **Step 3: Implement both classes** (`@Transactional(readOnly = true)` on the service)

- [ ] **Step 4: Run, expect PASS**

- [ ] **Step 5: Commit** `feat(live): read leg and pairing live scores`

---

### Task 4: racecast `/v1/live` feeds and reads the live state

**Files:**
- Modify: `src/main/java/org/ctc/racecast/api/LiveState.java` (`Row` gains `@JsonProperty("game_pos") Integer gamePos` and `String status`)
- Modify: `src/main/java/org/ctc/racecast/RacecastLiveService.java`
- Modify: `src/test/java/org/ctc/racecast/RacecastLiveServiceIT.java` (provisional assertion becomes `isTrue()`; existing scores stay)
- Modify: `.claude/rules/racecast.md` (live-score paragraph: provisional marker, telemetry memory, manual entries)

**Interfaces:**
- Consumes: `LiveTelemetryMemory.remember`, `LiveScoreService.leg`/`board` (Task 3).

Behaviour: in race mode, matched rows go into `LiveTelemetryMemory`: position = `gamePos` when present, else `pos` (current racecast); rows with status `no_sender` or `dc` go into `withoutSender`. Qualifying mode keeps writing `RacecastQualifyingMemory`. The answer comes from `LiveScoreService.board`; leg view and the eight-second Leg/Total switch stay; `WidgetValue.provisional` is `true` while any shown leg is unsaved, else null.

- [ ] **Step 1: Write the failing ITs** in `RacecastLiveServiceIT`

```java
givenRowsWithGamePositions_whenScoringLive_thenGamePositionsCountNotRacecastOrder()
givenOldRacecastWithoutGamePos_whenScoringLive_thenPosCountsAsBefore()
givenNoSenderRowAndManualEntry_whenScoringLive_thenManualPositionScores()
givenUnsavedLeg_whenScoringLive_thenValueIsProvisional()
```

- [ ] **Step 2: Run, expect FAIL**

Run: `./scripts/test-feedback.py integration RacecastLiveServiceIT --unit RacecastQualifyingMemoryTest`

- [ ] **Step 3: Implement**

- [ ] **Step 4: Run, expect PASS; also `RacecastLiveControllerIT`**

- [ ] **Step 5: Commit** `feat(racecast): answer live score from the shared live state`

---

### Task 5: Admin live entry page

**Files:**
- Create: `src/main/java/org/ctc/admin/controller/LiveEntryController.java` (`/admin/races/{id}/live`)
- Create: `src/main/java/org/ctc/admin/dto/LiveEntryForm.java` (`int revision`, `LiveMode mode`, `List<LiveEntryForm.Row> rows` with `driverId`, `racePosition`, `qualiPosition`, `fastestLap`)
- Create: `src/main/resources/templates/admin/race-live.html`
- Create: `src/main/resources/static/admin/js/race-live.js`
- Modify: `src/main/resources/static/admin/css/admin.css` (append only)
- Modify: `templates/admin/race-detail.html`, `templates/admin/match-detail.html` (link "Live positions")
- Test: `src/test/java/org/ctc/admin/controller/LiveEntryControllerIT.java`, `src/test/java/org/ctc/e2e/LiveEntryE2ETest.java`

**Interfaces:**
- Consumes: `LiveScoreService.leg`, `LiveEntryService.save`, `LiveShareService.link` (Task 6; render the link block only when Task 6 exists, so build Task 6 first if executing out of order).
- Produces: `GET /admin/races/{id}/live`, `POST /admin/races/{id}/live` (save, redirect with flash), `POST /admin/races/{id}/live/take-over` (copies the current effective positions into manual values and sets `MANUAL`), `GET /admin/races/{id}/live/state.json` (LegView for polling every 5 s).

Page content per spec: rows sorted by effective position with team, source label (`telemetry`, `no sender`, `manual`, `stale`), shift marker "P3 → P4" when `entered != position`, inputs for race position (enabled for no-sender rows in telemetry mode and all rows in manual mode), qualifying position, fastest lap radio; telemetry age; warnings; leg score and match total; mode radio; "Copy chat line" producing `Provisional: <first> <a> : <b> <second> · Leg N` plus ` · Total x : y` for several legs (string built by the service, not the template); public link. Works without JS except polling and copy.

- [ ] **Step 1: Write failing controller ITs**

```java
givenLeg_whenOpeningLivePage_thenLineupDriversAndChatLineShown()
givenValidForm_whenSaving_thenRedirectWithSuccessAndRevisionRaised()
givenStaleRevision_whenSaving_thenErrorMessageAndInputsKept()
givenTelemetry_whenTakingOver_thenModeManualWithCurrentPositions()
```

- [ ] **Step 2: Run, expect FAIL**

Run: `./scripts/test-feedback.py integration LiveEntryControllerIT --unit LivePositionResolverTest`

- [ ] **Step 3: Implement controller, form, template, JS, CSS**

- [ ] **Step 4: Run, expect PASS**

- [ ] **Step 5: E2E** `givenAdminEntersPositions_whenSaving_thenScoreUpdates()` in `LiveEntryE2ETest`; visual check desktop and mobile with `playwright-cli`, screenshots in `.screenshots/`.

- [ ] **Step 6: Commit** `feat(admin): enter live positions per leg`

---

### Task 6: Share tokens and public live page

**Files:**
- Create: `src/main/java/org/ctc/live/LiveShareService.java`
- Create: `src/main/java/org/ctc/live/web/LivePageController.java`, `LiveSecurityConfig.java`, `LiveRequestLimiter.java`
- Create: `src/main/resources/templates/live/board.html`, `src/main/resources/static/live/live.js`, `src/main/resources/static/live/live.css`
- Modify: `templates/admin/match-detail.html` and the playoff matchup detail template (issue/revoke link)
- Modify: `src/main/resources/application.yml` (`ctc.live.trusted-proxies`, default `127.0.0.1/32,::1/128`)
- Test: `src/test/java/org/ctc/live/LiveShareServiceIT.java`, `src/test/java/org/ctc/live/web/LivePageControllerIT.java`, `src/test/java/org/ctc/live/web/LiveSecurityIT.java` (prod profile, pattern of `RacecastSecurityIT`), `src/test/java/org/ctc/live/web/LiveRequestLimiterTest.java`, `src/test/java/org/ctc/e2e/PublicLivePageE2ETest.java`

**Interfaces:**
- Consumes: `LiveScoreService.board` (Task 3), `RacecastReference`.
- Produces:
  - `LiveShareService.issue(RacecastReference) -> String token` (32 random bytes, base64url without padding; revokes the previous active token of that reference); `revoke(RacecastReference)`; `link(RacecastReference) -> Optional<String>` relative URL `/live/<token>`; `resolve(String token) -> Optional<RacecastReference>`.
  - `GET /live/{token}` (HTML), `GET /live/{token}/state.json` (board JSON). Unknown or revoked token: 404 with a plain page, no details.
  - Admin: `POST /admin/live-links/{ref}/issue`, `POST /admin/live-links/{ref}/revoke`.

Security: `@Profile({"prod","docker"})` chain `securityMatcher("/live/**")`, `@Order(Ordered.HIGHEST_PRECEDENCE + 1)`, stateless, GET only (`HttpMethod.GET` permitAll, others denied), no Basic, no form login, CSRF unchanged (GET only). `LiveRequestLimiter` as filter: 120 requests per minute per client; client = rightmost `X-Forwarded-For` entry when `remoteAddr` is in `ctc.live.trusted-proxies`, else `remoteAddr`; 429 when exceeded. The board JSON is cached per reference for 2 s to bound DB work under many viewers.

Page: title, legs with status (Final / Live / Upcoming), current leg positions with PSN ID and team colour (`Team.primaryColor`), leg score and match total side by side, label "Provisional" only for unsaved legs, last change time. First render server-side; `live.js` polls `state.json` every 5 s and replaces content through DOM APIs (no `innerHTML` with data).

- [ ] **Step 1: Write failing tests**

```java
// LiveShareServiceIT
givenIssuedToken_whenIssuingAgain_thenOldTokenResolvesNothing()
// LivePageControllerIT
givenToken_whenOpeningPage_thenPositionsAndProvisionalScoreShown()
givenAllLegsSaved_whenReadingState_thenFinalScoreWithoutProvisional()
givenRevokedToken_whenOpeningPage_then404WithoutPairingName()
// LiveSecurityIT (prod)
givenNoCredentials_whenGettingLivePage_then200()
givenNoCredentials_whenPostingToLive_thenRejected()
givenNoCredentials_whenGettingAdmin_then401()
// LiveRequestLimiterTest
givenUntrustedRemoteWithForwardedHeader_whenCounting_thenRemoteAddressIsTheClient()
given121RequestsInOneMinute_whenFiltering_thenLastAnswers429()
```

- [ ] **Step 2: Run, expect FAIL**

Run: `./scripts/test-feedback.py integration LivePageControllerIT --unit LiveRequestLimiterTest` (then `LiveShareServiceIT`, `LiveSecurityIT`)

- [ ] **Step 3: Implement**

- [ ] **Step 4: Run, expect PASS**

- [ ] **Step 5: E2E** `givenSharedLink_whenAdminSavesPositions_thenPublicPageUpdatesWithinTenSeconds()`; visual check desktop and mobile.

- [ ] **Step 6: Commit** `feat(live): public live page per pairing`

---

### Task 7: Results editor prefill from live state

**Files:**
- Modify: `src/main/java/org/ctc/admin/controller/RaceController.java` (`results`: `@RequestParam(required = false) Boolean live`)
- Create: `src/main/java/org/ctc/admin/service/LiveResultPrefillService.java`
- Modify: `templates/admin/race-results.html` (note "Prefilled from live positions"), `templates/admin/race-live.html` (button "Open in results editor")
- Test: `src/test/java/org/ctc/admin/service/LiveResultPrefillServiceIT.java`

**Interfaces:**
- Consumes: `LiveScoreService.leg` (Task 3), `RaceResultForm`.
- Produces: `LiveResultPrefillService.prefill(UUID raceId, List<RaceResultForm> editorRows) -> Optional<List<RaceResultForm>>`, empty when the leg has no live state; unplaced drivers keep their editor row with position 0 and a note naming them.

- [ ] **Step 1: Failing ITs**

```java
givenLiveState_whenPrefilling_thenEditorRowsCarryLivePositionsQualiAndFastestLap()
givenUnplacedDriver_whenPrefilling_thenNoteNamesDriver()
givenNoLiveState_whenOpeningEditorWithLive_thenErrorMessage()   // "There are no live positions for this race."
```

- [ ] **Step 2–4: Run FAIL, implement, run PASS**

Run: `./scripts/test-feedback.py integration LiveResultPrefillServiceIT --unit LivePositionResolverTest`

- [ ] **Step 5: Commit** `feat(admin): prefill race results from live positions`

---

### Task 8: Docs and host guide

**Files:**
- Modify: `.claude/rules/scoring.md` or new `.claude/rules/live.md` with `paths` for `src/main/java/org/ctc/live/**`, `templates/live/**`, `static/live/**`; add it to the area rules list in `CLAUDE.md`
- Modify: `deploy/guides/host.md`, `deploy/guides/operations.md`: replace "Never enable Funnel for CTC" and "never attach CTC to courtside's public 443 route" with: port 443 carries only CTC's Funnel route `sudo tailscale funnel --bg --https=443 --set-path=/live http://127.0.0.1:9092/live`, after courtside UAT and `/console` moved to a tailnet-only port; 10000 stays the courtside TCD test, 8443 stays free as a reserved Funnel port after Mailpit moved to a tailnet-only port, 9443 CTC Serve only; update the existing mentions of Mailpit on 8443; disable with `sudo tailscale funnel --https=443 --set-path=/live off`; verify that `https://<host>/admin`, `/racecast` and `/` answer 404 from Tailscale and that `/live/<token>` works from outside the tailnet
- Modify: `README.md` (feature list)
- Note in the PR: Wiki page update for admins

- [ ] **Step 1: Write the docs**
- [ ] **Step 2: Commit** `docs: live scoring rules and Funnel route`

---

## Execution notes

- Branch `feature/live-scoring` from current `origin/master`; this plan and the spec move with it.
- This host has no JDK: run `./scripts/test-feedback.py` inside the `ctc-build:jdk25` container with `--maven-repo /home/jegr/.cache/ctc-m2-repo`, `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=<checkout>/data/build-tmp` and `PLAYWRIGHT_BROWSERS_PATH=/home/jegr/.cache/ctc-playwright`.
- Draft PR after Task 2, complete exact-head CI before merge; no local full build.
- The racecast change (game position field `game_pos`, `no_sender` rows, sending without snapshot) is a separate plan in `gt-racing-broadcast`. Task 4 already tolerates the old racecast.
