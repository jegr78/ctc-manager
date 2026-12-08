# racecast league graphics: CTC side, implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** CTC stores every pre-match broadcast graphic when it is generated and the racecast league service names and serves the ones a race has.

**Architecture:** A `BroadcastGraphicStore` keeps one file per graphic and scope under `uploads/broadcast/`, written atomically. A `BroadcastGraphicService` renders through the existing graphic services and stores the result; controllers and `DiscordPostService` call it instead of the renderers. `RacecastGraphicsService` resolves a race's graphics (per-race files plus matchday, round and season files), and the league service lists them per race item and serves them under fixed slugs.

**Tech Stack:** Java 25, Spring Boot 4, Thymeleaf render templates, Playwright rendering (excluded from coverage), JUnit 5, MockMvc.

**Spec:** `docs/superpowers/specs/2026-12-08-racecast-league-graphics-design.md`

## Global Constraints

- The league service only adds fields; `v` stays 1 and `overlay_url` plus `GET /racecast/v1/overlay/{race}.png` stay.
- Graphic names, exactly: `Overlay`, `Lineups`, `Race Info`, `Lobby Settings`, `Matchups`, `Schedule`, `Power Rankings`, `Standings`.
- URL slugs, exactly: `overlay`, `lineups`, `race-info`, `lobby-settings`, `matchups`, `schedule`, `power-rankings`, `standings`.
- `graphics` lists only names whose file exists; order as in the name list above.
- Every failure under `/racecast/` answers versioned JSON through `RacecastErrorResolver`; the key chain is unchanged.
- No render on request: the league service serves stored files only.
- Controllers stay thin; no Flyway migration (files only, no entity).
- Tests follow Given-When-Then names; new ITs carry `@Tag("integration")`; local checks only through `./scripts/test-feedback.py`.
- Comments: one reason, one sentence, no history.

## Review Focus

1. Power rankings stored for season year 2027 number 1 are found for a race of either `Season` row sharing year and number (seasons split per group share both); test in Task 4.
2. A playoff race resolves Matchups and Schedule from its round, not its matchday; test in Task 4.
3. A file replaced while racecast downloads it is either the old or the new PNG, never a truncated one; test in Task 1 (store goes through a temporary sibling and an atomic move).
4. A slug that is not in the list (`../x`, `Overlay`, `power_rankings`) answers 404 JSON, never a file; test in Task 5.
5. A regular phase with groups stores one combined standings image, not one per group; test in Task 3.

---

### Task 1: BroadcastGraphicStore

**Files:**
- Create: `src/main/java/org/ctc/admin/service/BroadcastGraphicStore.java`
- Test: `src/test/java/org/ctc/admin/service/BroadcastGraphicStoreTest.java`

**Interfaces:**
- Produces:
  - `enum BroadcastGraphicStore.Kind { MATCHUPS, SCHEDULE }`
  - `void storeMatchday(UUID matchdayId, Kind kind, byte[] png)`, `Optional<Path> matchday(UUID matchdayId, Kind kind)`
  - `void storeRound(UUID roundId, Kind kind, byte[] png)`, `Optional<Path> round(UUID roundId, Kind kind)`
  - `void storePowerRankings(int year, int number, byte[] png)`, `Optional<Path> powerRankings(int year, int number)`
  - `void storeStandings(UUID seasonId, byte[] png)`, `Optional<Path> standings(UUID seasonId)`

Layout below `${app.upload-dir}/broadcast/`: `matchdays/<id>/matchups.png`, `matchdays/<id>/schedule.png`, `playoff-rounds/<id>/matchups.png`, `playoff-rounds/<id>/schedule.png`, `power-rankings/<year>-<number>.png`, `seasons/<id>/standings.png`. Write to a temporary file in the target directory, then `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)` (the pattern of `RacecastGraphicFiles.store`). A failure throws `UncheckedIOException`.

- [ ] **Step 1: Write the failing tests** with a `@TempDir` upload dir:
  - `givenStoredMatchups_whenReadingTheMatchday_thenTheFileHoldsThePng`: store `{1,2}`, `matchday(id, MATCHUPS)` is present and holds `{1,2}`; `matchday(id, SCHEDULE)` is empty.
  - `givenAStoredGraphic_whenStoringAgain_thenTheNewBytesReplaceItAndNoTemporaryFileStays`: second store `{3}`; the directory lists exactly `matchups.png` holding `{3}`.
  - `givenPowerRankingsOfAYearAndNumber_whenReadingAnotherNumber_thenNothing`.
- [ ] **Step 2:** `./scripts/test-feedback.py unit BroadcastGraphicStoreTest`; expected: compilation failure.
- [ ] **Step 3:** Implement as a `@Component` taking `@Value("${app.upload-dir:uploads}") String uploadDir`.
- [ ] **Step 4:** Same command; expected: 3 passed.
- [ ] **Step 5:** Commit `feat(racecast): store broadcast graphics per matchday, round and season`.

### Task 2: Store what is rendered

**Files:**
- Create: `src/main/java/org/ctc/admin/service/BroadcastGraphicService.java`
- Modify: `src/main/java/org/ctc/discord/service/DiscordPostService.java` (`postMatchdayPairings`, `postMatchdaySchedule`, `postPowerRankings`)
- Modify: `src/main/java/org/ctc/admin/controller/MatchdayController.java` (schedule download), `PlayoffController.java` (round overview and schedule downloads), `PowerRankingsController.java` (download)
- Test: `src/test/java/org/ctc/admin/service/BroadcastGraphicServiceTest.java`

**Interfaces:**
- Consumes: Task 1.
- Produces, each rendering through today's service and storing before returning the bytes:
  - `byte[] matchdayPairings(Matchday)` (`MatchdayPairingsGraphicService.generatePairings`, `Kind.MATCHUPS`)
  - `byte[] matchdaySchedule(Matchday)` (`MatchdayScheduleGraphicService.generateSchedule`, `Kind.SCHEDULE`)
  - `byte[] roundOverview(PlayoffRound)` (`PlayoffRoundOverviewGraphicService.generateOverview`, `Kind.MATCHUPS`)
  - `byte[] roundSchedule(PlayoffRound)` (`PlayoffRoundScheduleGraphicService.generateSchedule`, `Kind.SCHEDULE`)
  - `byte[] powerRankings(int year, int number, String subtitle, List<UUID> teamIds)`
  - all `throws IOException` like the renderers.

The matchday overview download stays unstored: the user named the pairings as Matchups.

- [ ] **Step 1: Write the failing tests** with mocked renderers and a real store on a temp dir: one test per method, `given…_whenRendering_thenTheBytesAreReturnedAndStored` asserting the returned array and the stored file are equal; plus `givenTheRendererFails_whenRendering_thenNothingIsStored` (IOException propagates, store empty).
- [ ] **Step 2:** `./scripts/test-feedback.py unit BroadcastGraphicServiceTest`; expected: compilation failure.
- [ ] **Step 3:** Implement; then `grep -rn "generatePairings\|generateSchedule\|generateOverview\|generateRankings" src/main/java` and switch every caller listed above to the facade. Results graphics keep their renderers.
- [ ] **Step 4:** Unit test plus `./scripts/test-feedback.py integration 'MatchdayControllerIT,PlayoffControllerIT,PowerRankingsControllerIT' --unit BroadcastGraphicServiceTest` (whichever of these ITs exist, `ls src/test/java/org/ctc/admin/controller`); expected: all pass.
- [ ] **Step 5:** Commit `feat(racecast): every rendered matchup, schedule and power ranking is kept for the broadcast`.

### Task 3: Regular season standings, combined over groups

**Files:**
- Modify: `src/main/java/org/ctc/admin/service/StandingsGraphicService.java`
- Create: `src/main/resources/templates/admin/standings-combined-render.html` only if the existing standings template cannot fit every team of a phase; otherwise add a combined variant flag to the existing template context.
- Modify: `BroadcastGraphicService` (`byte[] regularStandings(Season season, SeasonPhase phase)`), `DiscordPostService.postStandings`
- Test: `src/test/java/org/ctc/admin/service/StandingsGraphicServiceTest.java` (create if absent)

**Interfaces:**
- Produces: `StandingsGraphicService.standingsHtml(Season, SeasonPhase, boolean combined)` returning the render HTML (testable without Playwright), and `byte[] generateCombinedStandings(Season, SeasonPhase)`; `BroadcastGraphicService.regularStandings` stores through `storeStandings(season.getId(), …)` and is called by `postStandings` when `phase.getPhaseType() == PhaseType.REGULAR`.

Combined rows come from `standingsService.calculateStandings(phase.getId(), null)`, the ordering of the website's combined GROUPS view. A phase without groups stores its single graphic.

- [ ] **Step 1: Write the failing tests:**
  - `givenAGroupPhaseWithTwoGroupsOfFour_whenBuildingTheCombinedHtml_thenAllEightTeamsAppearInCombinedOrder` (fixture via `TestHelper`, test-prefixed teams).
  - In `BroadcastGraphicServiceTest`: `givenARegularGroupPhase_whenStoringStandings_thenOneCombinedImageIsStored` (renderer mocked, exactly one `generateCombinedStandings` call, no per-group call).
- [ ] **Step 2:** Run; expected: failures on the missing methods.
- [ ] **Step 3:** Implement. Check the template visually with `playwright-cli` for 8 and 16 teams; screenshots to `.screenshots/`.
- [ ] **Step 4:** Run the tests; expected: pass.
- [ ] **Step 5:** Commit `feat(standings): a combined regular season standings graphic over all groups`.

### Task 4: A race's graphics

**Files:**
- Create: `src/main/java/org/ctc/racecast/RacecastGraphics.java` (the name and slug list)
- Create: `src/main/java/org/ctc/racecast/RacecastGraphicsService.java`
- Test: `src/test/java/org/ctc/racecast/RacecastGraphicsServiceIT.java` (`@Tag("integration")`)

**Interfaces:**
- Consumes: Task 1; the per-race paths `/uploads/races/<id>/{overlay,lineup,settings,lobby-settings}.png`.
- Produces:
  - `enum RacecastGraphics { OVERLAY("Overlay","overlay"), LINEUPS("Lineups","lineups"), RACE_INFO("Race Info","race-info"), LOBBY_SETTINGS("Lobby Settings","lobby-settings"), MATCHUPS("Matchups","matchups"), SCHEDULE("Schedule","schedule"), POWER_RANKINGS("Power Rankings","power-rankings"), STANDINGS("Standings","standings"); String displayName(); String slug(); static Optional<RacecastGraphics> bySlug(String) }`
  - `List<RacecastGraphics> available(Race race)` in enum order, and `Optional<Path> file(UUID raceId, RacecastGraphics graphic)`.

Resolution: per-race kinds from the race's upload dir; Matchups and Schedule from `race.getPlayoffMatchup().getRound()` when set, else `race.getMatchday()`; Power Rankings from `matchday.getSeason()` year and number; Standings from that season id. `file` loads the race (`@Transactional(readOnly = true)`) and answers empty for an unknown race.

- [ ] **Step 1: Write the failing tests** (fixture `TestHelper.createFullSeasonFixture`, files written through `FileStorageService.resolve` and the store, removed in `finally`):
  - `givenNoGraphics_whenListing_thenNothing`.
  - `givenLineupAndMatchdayMatchups_whenListing_thenLineupsThenMatchupsInOrder`.
  - `givenAPlayoffRace_whenListing_thenMatchupsComeFromItsRound` (store matchday matchups too; the path returned is the round's).
  - `givenPowerRankingsOfTheSeasonsYearAndNumber_whenListing_thenTheyAreListed`.
- [ ] **Step 2:** `./scripts/test-feedback.py integration RacecastGraphicsServiceIT --unit BroadcastGraphicStoreTest`; expected: compilation failure.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Same command; expected: pass.
- [ ] **Step 5:** Commit `feat(racecast): resolve the broadcast graphics of a race`.

### Task 5: League service lists and serves them

**Files:**
- Modify: `src/main/java/org/ctc/racecast/api/EventInfo.java`, `RacecastEventService.java`, `web/RacecastController.java`
- Test: `src/test/java/org/ctc/racecast/RacecastOverlayControllerIT.java` (rename to `RacecastGraphicsControllerIT` and extend), `RacecastSecurityIT.java`

**Interfaces:**
- Consumes: Task 4.
- Produces: `EventInfo.EventRace(String race, String title, @JsonProperty("overlay_url") String overlayUrl, List<EventGraphic> graphics)` with `@JsonInclude(NON_EMPTY)` on `graphics`; `record EventGraphic(String name, String url)`; route `GET /racecast/v1/graphics/{raceId}/{slug}.png` (IMAGE_PNG, `FileSystemResource`, unknown slug or missing file → `UnknownReferenceException`).

The controller makes every graphic URL absolute like `overlay_url` today.

- [ ] **Step 1: Write the failing tests:**
  - `givenLineupAndOverlay_whenLoadingTheEvent_thenTheLegListsBothWithAbsoluteUrlsAndServesThem`: `$.races[0].graphics[0].name == "Overlay"`, `[1].name == "Lineups"`, url `http://localhost/racecast/v1/graphics/<race>/lineups.png`; GET returns the bytes; `overlay_url` still present.
  - `givenNoGraphics_whenLoadingTheEvent_thenNoGraphicsField` (`$.races[0].graphics` does not exist).
  - `givenAnUnknownSlug_whenFetching_thenNotFoundAsVersionedJson` for `power_rankings`, `Overlay`, `..%2Fx`.
  - Security: no bearer on `/racecast/v1/graphics/{race}/lineups.png` → 401 JSON.
- [ ] **Step 2:** `./scripts/test-feedback.py integration 'RacecastGraphicsControllerIT,RacecastSecurityIT' --unit RacecastTextTest`; expected: failures.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Same command plus `RacecastEventServiceIT`; expected: pass. Falsify the file-exists check and the slug lookup once each (temporary commit, restore from `git stash create` snapshot).
- [ ] **Step 5:** Commit `feat(racecast): the league event lists and serves each leg's broadcast graphics`.

### Task 6: Docs

**Files:** `CLAUDE.md` (racecast league service paragraph), `README.md`, GitHub Wiki page on racecast (text handed to the user if the wiki is not writable).

- [ ] **Step 1:** Document the names, slugs, where each graphic is generated, that the matchday overview download is not stored and that backups leave `uploads/broadcast/` out like other generated graphics.
- [ ] **Step 2:** Commit `docs(racecast): broadcast graphics through the league service`.
