# Team Stats Card Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `/stats team` shows a card in the design of the season's Team Card with the live figures of the answer, without any Discord request starting a browser.

**Architecture:** "Generate" on the Team Cards page renders a second picture without name and figures and stores it beside the card. `StoredTeamCards` picks the background for an answer, `TeamStatsCardPainter` writes name and figures onto it with Java 2D. The text drawing of `DriverCardPainter` moves into a shared class.

**Tech Stack:** Java 25, Spring Boot 4, Thymeleaf, Playwright Chromium (admin page only), Java 2D

**Spec:** `docs/superpowers/specs/2027-01-01-team-stats-card-design.md`. Its section "Best result" is already released in v1.133.1.

## Global Constraints

- No Discord path calls `generateCard`, `generateWithStatsBackground`, `generateAllCards`, `TeamCardRenderer` or `SandboxedHtmlRenderer`.
- Cards that `DiscordPostService.ensureCardOnDisk` or `MatchController` generate write no background. Both keep calling `generateCard`.
- `/teamcard`, the Team Card, the driver card, the limits and the share button IDs do not change.
- Without a usable background `/stats team` answers with text. The Team Card never steps in.
- Background: PNG, 1080 x 1920, at most `PickGatewayMessage.Image.MAX_BYTES`, at `team-cards/<season ID>/stats/<TeamCardService.fileName>.png`. Stored files are decoded with `ImagePixels.decode`.
- Labels, exactly: RANK, POINTS, MATCHES, WIN RATE, WINS, LOSSES, SCORED, CONCEDED, DIFFERENCE, RACES, headline TEAM STATS, period "ALLTIME" or the season title in capitals.
- No migration, no new setting, no new dependency. All texts are English. Logs name IDs and exception classes only.
- Tests: `givenContext_whenAction_thenResult`, `@Tag("integration")` on `*IT`, invented test data, no comment noise.
- Run tests with `./scripts/test-feedback.py` in the `ctc-build:jdk25-git` container, one run at a time. The complete suite runs only in CI.

## Review Focus

- The team's colours or logo were changed after the last "Generate": figures keep the colours of the stored picture (Task 5).
- The background is empty, damaged, of another size or above 8 MB: the answer arrives as text (Tasks 4 and 5).
- A replaced team and its successor share a short name and so a file name: the replaced one never overwrites the background of the successor (Task 3).
- A sub-team is chosen alltime: picture, name and figures are all those of the parent (Tasks 4 and 6).
- Rendering the background fails on "Generate": the page shows the error and the old pair of files stays (Task 3).

## Files

| File | Responsibility |
|---|---|
| `discord/cards/CardText.java` (new) | a text with place, size and colour; fits and draws it; writes the PNG |
| `discord/cards/DriverCardPainter.java` | only the layout of the driver card |
| `discord/cards/TeamStatsCardPainter.java` (new) | writes a `TeamStats` onto a stored background |
| `domain/stats/TeamStats.java`, `domain/service/TeamStatsService.java` | short name and best place |
| `templates/admin/team-stats-card-render.html` (new) | the background |
| `admin/service/TeamCardService.java` | renders and stores the background, names teams without one |
| `admin/service/StoredTeamCards.java` | which background belongs to an answer |
| `discord/picks/StatsInteractionHandler.java` | puts both together |

Java paths are below `src/main/java/org/ctc/`, templates below `src/main/resources/`, tests mirror them below `src/test/java/org/ctc/`.

---

### Task 1: Share the text drawing of the driver card

**Files:**
- Create: `discord/cards/CardText.java`
- Modify: `discord/cards/DriverCardPainter.java`
- Test: `CardTextTest` (new), `DriverCardPainterTest`

**Interfaces:**
- Produces, all package-private in `CardText`:
  - `record CardText(String value, int x, int baseline, int size, int maxWidth, Align align, Color color)`, `enum Align { LEFT, CENTER, RIGHT }`
  - `Fitted fit(Font base)` with `record Fitted(String value, Font font, double width)`
  - `static byte[] draw(BufferedImage background, Font font, List<CardText> texts, Consumer<Graphics2D> before) throws IOException`: copies the background into a new `TYPE_INT_RGB` image, runs `before`, draws the texts, returns the PNG.
  - `static Font font() throws IOException, FontFormatException`: the bundled `ConthraxSb.ttf`.

- [ ] **Step 1: Move the test first.** Move `givenLongTexts_whenFitting_thenTheyShrinkAndAreCutOnlyAtTheSmallestSize` to `CardTextTest` on `new CardText(...).fit(font)` with the same assertions. Change `DriverCardPainterTest` to `CardText::value`, `CardText::x`, `CardText::baseline` and `CardText.Align`. Add to `CardTextTest`:

```java
@Test
void givenBackground_whenDrawing_thenItIsCopiedAndNotChanged() throws Exception {
    // given
    var background = new BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB);
    background.setRGB(0, 0, 0xFF1D7AFF);
    // when
    var card = ImageIO.read(new ByteArrayInputStream(CardText.draw(background, CardText.font(),
            List.of(new CardText("42", 20, 80, 60, 160, Align.LEFT, Color.WHITE)), graphics -> { })));
    // then
    assertThat(card.getRGB(0, 0)).isEqualTo(0xFF1D7AFF);
    assertThat(IntStream.range(20, 120).filter(x -> card.getRGB(x, 60) == 0xFFFFFFFF).count()).as("the text is drawn").isPositive();
    assertThat(IntStream.range(20, 120).filter(x -> background.getRGB(x, 60) != 0).count()).as("the background stays reusable").isZero();
}
```

- [ ] **Step 2: Run** `unit CardTextTest,DriverCardPainterTest`. Expected: compile error, `CardText` is missing.
- [ ] **Step 3: Move the code.** `fit`, `fits`, `width`, `SMALLEST`, `METRICS`, the rendering hints and the PNG writing go to `CardText` unchanged. `DriverCardPainter` keeps `texts(DriverStats)`, its background and the `catch` with the log line.
- [ ] **Step 4: Run** the same command. Expected: PASS, and `givenFigures_whenPaintingInParallel_thenEveryCardIsACompletePng` is unchanged apart from types.
- [ ] **Step 5: Commit** `refactor(discord): share the text drawing of the driver card`

### Task 2: Short name and best place in the team figures

**Files:**
- Modify: `domain/stats/TeamStats.java`, `domain/service/TeamStatsService.java`, `domain/stats/StatsFormat.java`, `domain/service/PlayoffTreeBuilder.java`
- Test: `TeamStatsServiceIT`, `StatsInteractionHandlerTest` (constructor calls), `CareerProfilePageGeneratorTest` if it builds a `TeamStats`

**Interfaces:**
- Produces: `TeamStats(UUID teamId, String name, String shortName, StatsPeriod period, …, String bestResult, int bestPlace, int playoffAppearances, …)`. `shortName` follows `name`, `bestPlace` follows `bestResult`; 0 means none and always in a season. `StatsFormat.ordinal(int)` is public and replaces `TeamStatsService.ordinal`.

- [ ] **Step 1: Write the failing assertions** in `TeamStatsServiceIT`: in `givenParentWithSubteam_whenReadingAlltimeStats_thenRollUpLikeTheAlltimeStandings` add `assertThat(stats.shortName()).isEqualTo(fixture.awayTeam().getShortName())` and `assertThat(stats.bestPlace()).isEqualTo(2)`; in `givenSeasonScope_whenReadingTeamStats_thenMatchTheWebsiteStandingsRow` add `assertThat(stats.bestPlace()).isZero()`.
- [ ] **Step 2: Run** `integration TeamStatsServiceIT --unit StatsInteractionHandlerTest`. Expected: compile error on `shortName()`.
- [ ] **Step 3: Add the fields.** `alltime` passes `bestRank`, `season` passes 0. Search all usages of `new TeamStats(` and `TeamStatsService.ordinal` in `src/` and change each.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** `refactor(stats): carry short name and best place in the team figures`

### Task 3: Generate and store the background

**Files:**
- Create: `templates/admin/team-stats-card-render.html`
- Modify: `admin/service/TeamCardService.java`, `admin/controller/TeamCardController.java`, `templates/admin/team-cards.html`, `config/spotbugs-exclude.xml` (the `generateCard` entry also names the new method if SpotBugs reports it)
- Test: `TeamCardServiceTest`, `TeamCardControllerTest`, `TeamCardsWorkspaceE2ETest`

**Interfaces:**
- Produces in `TeamCardService`:
  - `String generateWithStatsBackground(SeasonTeam) throws IOException`, returns `getCardPath`
  - `List<String> generateAllCards(Season)` calls it for every team of `teamsWithCard`
  - `Path statsBackgroundFile(SeasonTeam)`, package-private
  - `boolean lacksStatsBackground(SeasonTeam)`: false for a replaced team and for a team that `teamsWithCard` leaves out, else whether the file is missing
- `CardState(SeasonTeam seasonTeam, Integer rating, boolean exists, String cardPath, boolean lacksStatsBackground)`

- [ ] **Step 1: Write the failing tests.** `TeamCardServiceTest`, with the real template engine and a mocked `TeamCardRenderer` as in `givenTeam_whenCardIsRendered_thenItShowsNameAndShortNameUnchanged`:
  - `givenTeam_whenGeneratingWithBackground_thenBothFilesAreStoredAndTheBackgroundHoldsNoFigures`: the renderer returns `{1}` for HTML containing `team-name` and `{2}` otherwise; card file holds `{1}`, `statsBackgroundFile` holds `{2}`; the background HTML contains `TEAM STATS`, every label of the constraints and the team's primary colour, and neither team name nor short name.
  - `givenFailingBackground_whenGenerating_thenTheOldPairStays`: both files exist with `{8}`, the second rendering throws `IOException`; the call throws and both files still hold `{8}`.
  - `givenReplacedTeamWithTheShortNameOfItsSuccessor_whenGeneratingAll_thenTheBackgroundIsThatOfTheSuccessor`: the replaced team has primary colour `#111111`, the successor `#ff8000`; no rendered background HTML contains `#111111`.
  - `givenCardForAPost_whenGenerating_thenNoBackgroundIsStored`: `generateCard` leaves `statsBackgroundFile` absent and renders once.
  - `givenTeams_whenAskingForMissingBackgrounds_thenReplacedTeamsAndParentsOfSubTeamsDoNotCount`.

  `TeamCardControllerTest`: change the two `generateCard` stubs of the page to `generateWithStatsBackground`; add `givenTeamsWithoutBackground_whenOpeningThePage_thenItSaysHowMany`: one of two teams lacks it, the page contains `1 team has no background for /stats team yet.` and the card of that team `No background for /stats team`.

- [ ] **Step 2: Run** `unit TeamCardServiceTest`. Expected: compile error on `generateWithStatsBackground`.
- [ ] **Step 3: Write the template.** Start from `docs/superpowers/specs/assets/team-stats-card/mockup.html`, which the owner approved. Keep its positions. Take the root variables, `--primary-vis`, rails, pinstripes, frame, stripes and body gradient from `team-card-render.html`, so that secondary and accent colours count as on the Team Card. Remove period, rank, "of N", points, team name, short name with its frame, cell values and the bottom line. Variables: those of `cardHtml` for colours, logo and font, plus `ctcLogoBase64` from `static/admin/img/ctc-logo-white.png`. A missing logo leaves the area empty.
- [ ] **Step 4: Implement the service.** Render card and background first, then `SandboxedHtmlRenderer.replace` for each. A replaced team gets its card only. The stats template is always the bundled one. Extract the colour, logo and font variables that `cardHtml` sets into one method for both.
- [ ] **Step 5: Implement the page.** Both POST handlers use the new methods. Above the grid, when at least one team lacks a background: `1 team has no background for /stats team yet.` or `N teams have no background for /stats team yet.`, followed by ` Run Generate All once for this season.` Each such team shows `No background for /stats team` below its file state. The hint under "Generate All" adds `It also stores the background of the /stats team card.` Counting belongs to the controller model, not to the template.
- [ ] **Step 6: Run** `unit TeamCardServiceTest,TeamCardServiceColorRobustnessTest` and then `integration MatchControllerTeamCardsRefreshIT,DiscordPostServiceTeamCardsIT --unit TeamCardControllerTest`. Expected: PASS.
- [ ] **Step 7: Look at it.** Start the dev profile, generate cards for a light and a dark team colour, a wide and a square logo, and compare the files under `stats/` with the mockup. Check the Team Cards page on desktop and at 390 px width with `playwright-cli`. Screenshots go to `.screenshots/`.
- [ ] **Step 8: Commit** `feat(admin): store a background for the team stats card`

### Task 4: Choose the background of an answer

**Files:**
- Modify: `admin/service/StoredTeamCards.java`
- Test: `StoredTeamCardsTest`

**Interfaces:**
- Consumes: `TeamCardService.statsBackgroundFile(SeasonTeam)`
- Produces: `Optional<byte[]> newestStatsBackground(UUID teamId)`, `Optional<byte[]> statsBackground(UUID teamId, UUID seasonId)`. `inSeason` goes away with its assertions in Task 6.

- [ ] **Step 1: Write the failing tests**
  - `givenBackgroundsInTwoSeasons_whenReadingTheNewest_thenItIsTheLaterSeason`
  - `givenNewestSeasonWithoutBackground_whenReading_thenTheOlderOneCountsOnlyAlltime`: `newestStatsBackground` finds the older one, `statsBackground(team, newer)` is empty.
  - `givenParentThatNeverRacedItself_whenReadingTheNewest_thenItsSubTeamLendsTheBackground`: sub-teams "Test Alpha B" and "Test Alpha A" in the newer season, "Test Alpha C" in the older one; the bytes are those of "Test Alpha A".
  - `givenParentWithAnOlderBackgroundOfItsOwn_whenReadingTheNewest_thenItWinsOverANewerSubTeam`
  - `givenReplacedTeam_whenReadingItsBackground_thenEmpty`
  - `givenUnusableBackground_whenReading_thenEmpty`: empty file, text, above `MAX_BYTES`, as in `givenUnusableFile_whenReading_thenEmpty`.
  - `givenOnlyATeamCard_whenReadingTheBackground_thenEmpty`
- [ ] **Step 2: Run** `unit StoredTeamCardsTest`. Expected: compile error.
- [ ] **Step 3: Implement.** Reading and checking a PNG file becomes one private method for cards and backgrounds. Order for alltime: own entries over all counted seasons from new to old, then entries whose team has `teamId` as parent, from new to old and by team name within a season.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(discord): choose the background of the team stats card`

### Task 5: Draw the card

**Files:**
- Create: `discord/cards/TeamStatsCardPainter.java`
- Modify: `PublicCardsRenderNothingTest` (add `discord/cards/TeamStatsCardPainter` and `discord/cards/CardText`, forbid `generateWithStatsBackground`)
- Test: `TeamStatsCardPainterTest` (new)

**Interfaces:**
- Consumes: `CardText` (Task 1), `TeamStats.shortName()`, `bestPlace()`, `StatsFormat.ordinal` (Task 2)
- Produces: `@Component TeamStatsCardPainter` with `Optional<byte[]> paint(TeamStats stats, byte[] background)` and package-private `static List<CardText> texts(TeamStats stats, Color team, Color onBar, Color accent)`

Positions (x, baseline, size, width, align, colour):

| Text | Place |
|---|---|
| period in capitals | 960, 153, 27, 420, right, team |
| rank, "-" for 0 | 116, 438, 180, 315, left, team |
| "of N", only with a rank | 120, 488, 34, 360, left, white |
| match points | 116, 682, 120, 325, left, white |
| team name | 540, 848, 78, 840, centre, black `#0b0b0d` or white |
| short name, letters 7 px apart (`TextAttribute.TRACKING` 0.28) | 540, 954, 25, 400, centre, accent, in a 2 px frame from y 918 to 972 with 28 px on both sides |
| eight values | 142 + column * 432, 1134 + row * 186, 100, 370, left, white |
| bottom line, parts joined by " · " | 540, 1806, 30, 800, centre, `#c4c4c8` |

Colours come from the background: team at pixel (10, 0), accent at (45, 0), bar at (540, 754). The name is black when `0.2126 r + 0.7152 g + 0.0722 b` of the bar is above 140, else white.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void givenAlltimeFigures_whenLayingOut_thenEveryValueStandsAtItsPlace() {
    // when
    var texts = texts(alltime(0, 1, 1, 3));
    // then
    assertThat(texts).extracting(CardText::value).containsExactly("ALLTIME", "2", "of 16", "84", "Test Racing Alpha", "T-ALF",
            "46", "61%", "28", "18", "3613", "3368", "+245", "57", "4 seasons · 1 playoff · 1 title · best 3rd");
    assertThat(texts.subList(6, 14)).extracting(CardText::x, CardText::baseline).containsExactly(tuple(142, 1134), tuple(574, 1134),
            tuple(142, 1320), tuple(574, 1320), tuple(142, 1506), tuple(574, 1506), tuple(142, 1692), tuple(574, 1692));
}
```

  `alltime(int draws, int playoffs, int titles, int bestPlace)` builds 46 matches, 28 wins, 18 losses, 3613:3368, 84 points, 57 races, 4 seasons. Further tests:
  - `givenDrawsAndNoPlayoffs_whenLayingOut_thenTheBottomLineNamesOnlyWhatThereIs`: `"4 seasons · best 3rd · 2 draws"`.
  - `givenSeason_whenLayingOut_thenTheBottomLineNamesGroupAndPlayoffResult`: `"Group A · Semifinal · 1 draw"`; without all three there is no bottom line.
  - `givenNegativeOrNoDifference_whenLayingOut_thenOnlyAPositiveOneHasASign`: `"-264"`, `"0"`.
  - `givenNoRank_whenLayingOut_thenShowADash`
  - `givenBackground_whenPainting_thenFiguresTakeItsColours`: a synthetic 1080 x 1920 picture with rail `#1d7aff`, pinstripe white and a yellow bar; the rank area holds `#1d7aff`, the bar holds `#0b0b0d`, pixel (0, 0) is unchanged. With a dark blue bar the name is white.
  - `givenLongestName_whenPainting_thenItStaysInsideTheBar`: 60 characters; columns below 120 and above 960 of the bar keep its colour.
  - `givenUnusableBackground_whenPainting_thenEmpty`: no image, a cut PNG, 1080 x 1080.
- [ ] **Step 2: Run** `unit TeamStatsCardPainterTest,PublicCardsRenderNothingTest`. Expected: compile error.
- [ ] **Step 3: Implement.** Decode with `ImagePixels.decode`; any other size than 1080 x 1920 gives an empty result. Failures are caught and logged like in `DriverCardPainter`: `The team stats card could not be drawn: {}` with the class name.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** `feat(discord): draw the team stats card`

### Task 6: Show the card in /stats team

**Files:**
- Modify: `discord/picks/StatsInteractionHandler.java`, `admin/service/StoredTeamCards.java` (remove `inSeason`)
- Test: `StatsInteractionHandlerTest`, `StoredTeamCardsTest`

**Interfaces:**
- Consumes: `newestStatsBackground`, `statsBackground` (Task 4), `TeamStatsCardPainter.paint` (Task 5)

- [ ] **Step 1: Write the failing tests.** Replace the tests of `/stats team` that use `cards.newest` or `cards.inSeason`:
  - `givenAlltimeTeam_whenAnswering_thenDrawTheFiguresOnTheNewestBackground`: image `team-stats-card.png` with the painter's bytes, embed footer null.
  - `givenSubTeamAlltime_whenAnswering_thenTheBackgroundIsThatOfTheTeamWhoseFiguresAreShown`: `stats.teamId()` is the parent, `identify` the sub-team; `newestStatsBackground(parent)` is read, the share ID still names the sub-team.
  - `givenSeason_whenAnswering_thenOnlyItsOwnBackgroundCounts`: `newestStatsBackground` is never called.
  - `givenNoBackgroundOrAFailedDrawing_whenAnswering_thenSendTheText`: image null, same embed.
  - `givenShareClickForATeam_whenClicking_thenTheCardIsDrawnAgainAndPosted`
- [ ] **Step 2: Run** `unit StatsInteractionHandlerTest,StoredTeamCardsTest`. Expected: FAIL, the handler has no painter for teams.
- [ ] **Step 3: Implement.** The handler gets `TeamStatsCardPainter` after `DriverCardPainter`. `StatsEmbeds.withCard` stays for `/teamcard`.
- [ ] **Step 4: Run** `unit StatsInteractionHandlerTest,StoredTeamCardsTest,TeamCardInteractionHandlerTest,PublicCardsRenderNothingTest`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(discord): show the team stats card in /stats team`

### Task 7: Documentation and a run in the simulation

**Files:**
- Modify: `.claude/rules/discord.md` ("Cards of /stats and /teamcard"), `README.md` (Team Cards, Public stats command), `docs/operations/discord-integration.md` ("Statistics and team cards"), `docs/superpowers/specs/2026-12-31-discord-stats-cards-design.md` (one line under the status: for `/stats team` the newer design applies)

- [ ] **Step 1: Write the texts.** They say: "Generate All" once per season after this release; `/stats team` shows live figures, so a card no longer has to be generated for its numbers; alltime figures of a sub-team stand on the card of the parent; backups hold no backgrounds.
- [ ] **Step 2: Run the simulation** with the runtime image (`sim/ctc-sim.sh`). Generate all cards of a season, send `/stats team` alltime and for a season, for a parent, a sub-team and a team without background, and share one answer. Look at every picture. Afterwards reset only the simulation's own data.
- [ ] **Step 3: Run** `integration TeamStatsServiceIT,DiscordPostServiceTeamCardsIT,MatchControllerTeamCardsRefreshIT,CareerProfilePageGeneratorIT --unit 'CardTextTest,DriverCardPainterTest,TeamStatsCardPainterTest,StoredTeamCardsTest,TeamCardServiceTest,TeamCardControllerTest,StatsInteractionHandlerTest,TeamCardInteractionHandlerTest,PublicCardsRenderNothingTest'`. Expected: PASS, nothing skipped.
- [ ] **Step 4: Commit** `docs(discord): describe the team stats card`

After the release: wiki pages `Discord-Integration.md` and `Graphics-and-Power-Rankings.md`. The owner deploys and runs "Generate All" once per season.
