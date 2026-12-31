# Discord Stats Cards Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `/stats` answers carry a picture, and `/teamcard` returns the newest stored Team Card, without any Discord request starting a browser.

**Architecture:** `PickGatewayMessage` gets an optional image that both transports send. `StoredTeamCards` reads the PNG files the admin generates, `DriverCardPainter` writes the figures onto a fixed background with Java 2D. `PublicAnswers` holds the shared flow of both public commands: limit per member, worker permit, private answer, visible share.

**Tech Stack:** Java 25, Spring Boot 4, JDA, Java 2D, Python stand-in for the simulation

**Spec:** `docs/superpowers/specs/2026-12-31-discord-stats-cards-design.md`

## Global Constraints

- No Discord path calls `TeamCardService.generateCard`, `cardBefore*`, `TeamCardRenderer` or `DiscordPostService.ensureCardOnDisk`.
- One answer per member every 10 seconds, `/stats` and `/teamcard` together. One visible share per member and minute, both together. Only delivered answers count; autocomplete, failed lookups and shares never start the 10 seconds. At most one request per member runs at a time.
- Both commands use the permits of `PublicWorkBudget`. No new thread pool.
- A picture above 8 MB (`8 * 1024 * 1024` bytes) is left out.
- Answers stay private, without mentions, names escaped with `PickInteractionViews.escape`. All texts are English.
- `/teamcard` runs with `app.discord.stats.enabled`. There is no new setting, no migration and no new dependency.
- No file name, path or user text in a log; user values only through `LogSanitizer`.
- Tests: `givenContext_whenAction_thenResult`, `@Tag("integration")` on `*IT`, invented test data, shared database left unchanged. No comment noise.
- Run tests with `./scripts/test-feedback.py`, one run at a time. This host has no JDK, so run it in the `ctc-build:jdk25-git` container. The complete suite runs only in CI.

## Review Focus

- The card file is empty, no PNG or above 8 MB: `/stats` answers with text, `/teamcard` says there is no card (Task 2).
- A PSN ID, nickname or team name with characters the font lacks, such as an emoji: the answer arrives without a picture (Task 3).
- A member sends the command twice before the first answer arrives: the second one is refused, the first one is unaffected (Task 4).
- The worker pool is full or the work throws: the member can ask again at once and is not locked out (Task 4).
- The season or its card is gone when someone presses an old share button: "No longer available" only privately, nothing in the channel (Task 6).

## Files

| File | Responsibility |
|---|---|
| `discord/picks/PickGatewayMessage.java` | image as part of a message |
| `admin/service/StoredTeamCards.java` (new) | which stored card belongs to a team, and its bytes |
| `discord/cards/DriverCardPainter.java` (new) | draws a `DriverStats` onto the background |
| `discord/picks/PublicReplyLimit.java` (new) | limits per member |
| `discord/picks/PublicAnswers.java` (new) | flow of a public answer and its share |
| `discord/picks/TeamCardInteractionHandler.java` (new) | `/teamcard` |

Java paths are below `src/main/java/org/ctc/`, tests mirror them below `src/test/java/org/ctc/`.

---

### Task 1: Send a picture with an answer

**Files:**
- Modify: `discord/picks/PickGatewayMessage.java`, `discord/picks/JdaPickGatewayResponse.java`, `sim/discord_standin/server.py`
- Test: `PickGatewayMessageTest` (new), `JdaPickGatewayResponseTest`, `SimulationGatewayTransportTest`, `sim/tests/test_discord_standin.py`

**Interfaces:**
- Produces: `PickGatewayMessage(String content, List<Button> buttons, Selection selection, Embed embed, Image image)`; the three- and four-argument constructors stay and pass `null`. `record Image(String name, byte[] bytes)`, `Image.MAX_BYTES = 8 * 1024 * 1024`.

- [ ] **Step 1: Write the failing tests**

`PickGatewayMessageTest`:

```java
// givenImageWithoutEmbed_whenCreating_thenRefuse
assertThatThrownBy(() -> new PickGatewayMessage("text", List.of(), null, null, new Image("driver-card.png", PNG)))
        .isInstanceOf(IllegalArgumentException.class);
// givenImageAboveTheLimit_whenCreating_thenRefuse: new byte[Image.MAX_BYTES + 1]
// givenImage_whenCallerChangesItsArray_thenTheMessageKeepsTheBytes: copy on the way in and out
```

`JdaPickGatewayResponseTest`, once for `replyPrivate`, once for `postVisible`:

```java
// givenEmbedWithImage_whenSending_thenAttachTheFileAndPointTheEmbedAtIt
assertThat(embed.getValue().getImage().getUrl()).isEqualTo("attachment://driver-card.png");
assertThat(files.getValue()).singleElement().extracting(FileUpload::getName).isEqualTo("driver-card.png");
verify(followup).setAllowedMentions(List.of());
```

`SimulationGatewayTransportTest`: the posted JSON holds `message.image.name` and `message.image.bytes` as Base64.

`test_discord_standin.py`, `test_given_follow_up_with_image_when_delivered_then_the_message_shows_it`: a follow-up with an image, once private and once in the channel, yields a message with one attachment of type `image/png`, and `GET` on its URL returns the bytes.

- [ ] **Step 2: Run them, expect failures**

`./scripts/test-feedback.py unit 'PickGatewayMessageTest,JdaPickGatewayResponseTest,SimulationGatewayTransportTest'` fails to compile, `python3 -B -m unittest discover -s sim/tests -p test_discord_standin.py` fails on the missing attachment.

- [ ] **Step 3: Implement**

`Image` accepts names matching `[a-z-]{1,40}\.png` and 1 to `MAX_BYTES` bytes, and clones the array in constructor and accessor. JDA: `addFiles(FileUpload.fromData(bytes, name))` on the `sendMessageEmbeds` action and `EmbedBuilder.setImage("attachment://" + name)`. Stand-in: `discord_message` also returns the attachments, built like `store_attachments`; all four callers pass them on, including the one that updates the placeholder.

- [ ] **Step 4: Run the tests of step 2, expect PASS**

- [ ] **Step 5: Commit** `feat(discord): let gateway answers carry a picture`

---

### Task 2: Find the stored Team Card

**Files:**
- Create: `admin/service/StoredTeamCards.java`
- Modify: `admin/service/TeamCardService.java` (`generateCard`), `admin/service/SandboxedHtmlRenderer.java` (`replace` package-private)
- Test: `StoredTeamCardsIT`, `TeamCardServiceTest`

**Interfaces:**
- Produces, on `@Service @Transactional(readOnly = true) StoredTeamCards`:

```java
record StoredCard(UUID seasonTeamId, UUID teamId, String teamName, UUID seasonId, String seasonTitle, LocalDate generatedOn, byte[] png) { }
Optional<StoredCard> newest(UUID teamId);
Optional<StoredCard> inSeason(UUID teamId, UUID seasonId);
Optional<StoredCard> bySeasonTeam(UUID seasonTeamId);
List<StatsChoice> choices(String query);
```

- [ ] **Step 1: Write the failing tests**

`StoredTeamCardsIT` writes small PNG files below the test upload folder at the path of `TeamCardService.getCardPath` and removes them again:

- `givenCardsInTwoSeasons_whenReadingTheNewest_thenItIsTheLaterSeasonByYearAndNumber`
- `givenNewestSeasonWithoutCard_whenReadingTheNewest_thenTheOlderCardWithItsOwnSeasonTitleIsReturned`
- `givenSeasonWithoutCard_whenReadingThatSeason_thenEmpty`, although another season has one
- `givenParentWhoseSubTeamsRace_whenReadingTheParent_thenEmptyEvenWithTheSameShortName`
- `givenSubTeam_whenReadingTheNewest_thenItsOwnCard`
- `givenEmptyForeignOrOversizedFile_whenReading_thenEmpty`: 0 bytes, `not a png`, `Image.MAX_BYTES + 1` bytes
- `givenTestSeason_whenListingChoices_thenItsTeamsAreMissing`; choices hold only teams with a card, at most 25, value is the team ID

`TeamCardServiceTest.givenFailingWrite_whenGeneratingACard_thenTheOldFileStays`: the renderer throws, the previous bytes are still there and no `.tmp` file is left.

- [ ] **Step 2: Run, expect failures**

`./scripts/test-feedback.py integration StoredTeamCardsIT --unit TeamCardServiceTest`

- [ ] **Step 3: Implement**

Seasons come from `StatsSeasonService.counted().reversed()`, membership from `TeamCardService.teamsWithCard(season)`. A file counts when its size is 1 to `Image.MAX_BYTES` and `ImageContent.detect` says PNG. `generatedOn` is the date of the last modification in `ZoneId.systemDefault()`. An `IOException` gives an empty result and `log.warn` with the season team ID. `choices` uses a `StatsCandidates` cache with the key `"cards"` and the label format of `TeamStatsService.candidates`. `generateCard` writes through `SandboxedHtmlRenderer.replace`.

- [ ] **Step 4: Run step 2 again, expect PASS**

- [ ] **Step 5: Commit** `feat(cards): look up the stored team card of a team`

---

### Task 3: Draw the driver card

**Files:**
- Create: `discord/cards/DriverCardPainter.java`, `src/main/resources/discord/driver-card-background.png` (copy of `docs/superpowers/specs/assets/driver-card/background.png`), `docs/superpowers/specs/assets/driver-card/README.md`
- Test: `discord/cards/DriverCardPainterTest.java`

**Interfaces:**
- Produces: `@Component DriverCardPainter` with `Optional<byte[]> paint(DriverStats stats)` and package-private `static List<Text> texts(DriverStats stats)`; `record Text(String value, int x, int baseline, int size, int maxWidth, Align align, Color color)`.

- [ ] **Step 1: Write the failing tests**

- `givenSeasonFigures_whenLayingOut_thenEveryValueStandsAtItsPlace`: the values of `texts` are `SEASON 5 - 2026`, `4`, `of 62`, `412`, `Test_Driver_07`, `Testy`, `Test Racing Alpha`, `14`, `3`, `7`, `2`, `4`, `P1`, `P4.6`, `29.4`, `1 guest race · 1 DSQ`
- `givenAlltime_whenLayingOut_thenShowAlltimeTheTeamsAndSeasons`: `ALLTIME`, `Test Alpha, Test Beta, Test Gamma +2`, `6 seasons · 3 guest races · 2 DSQs`
- `givenNoRankAndOnlyDisqualifications_whenLayingOut_thenShowDashes`: `-` for rank, best and average, no "of N"
- `givenNicknameMissingOrEqualToThePsnId_whenLayingOut_thenTheTeamMovesUp`: no nickname text, team baseline 944
- `givenLongestNames_whenPainting_thenEveryTextFitsItsWidth`: measured with the font after shrinking
- `givenCharactersTheFontLacks_whenPainting_thenEmpty`: `"日本"` as nickname
- `givenFigures_whenPainting_thenReturnAPngOf1080By1920BelowTheLimit`
- `givenTwoThreads_whenPainting_thenBothSucceed`

- [ ] **Step 2: Run, expect failures**

`./scripts/test-feedback.py unit DriverCardPainterTest`

- [ ] **Step 3: Implement**

Positions as in `Card.java.txt`, x / baseline / size / maximum width:

| Text | Place | Colour, alignment |
|---|---|---|
| scope, upper case | 960 / 153 / 27 / 420 | `#ffdd00`, right |
| rank | 116 / 438 / 180 / 315 | `#ffdd00`, left |
| "of N" | 120 / 488 / 34 / 360 | white, left |
| points | 116 / 682 / 120 / 325 | white, left |
| PSN ID | 540 / 848 / 78 / 840 | `#0b0b0d`, centre |
| nickname | 540 / 944 / 40 / 840 | white, centre |
| teams | 540 / 992 / 30 / 840 | `#c4c4c8`, centre |
| value n of 8 | 142 + (n % 2) * 432 / 1134 + (n / 2) * 186 / 100 / 370 | white, left |
| bottom line | 540 / 1806 / 30 / 800 | `#c4c4c8`, centre |

Text shrinks in steps of 2 down to size 20, then loses characters and gets "…". Load the font `static/admin/fonts/ConthraxSb.ttf` and the background once in the constructor. `Font.canDisplayUpTo` decides about missing characters. A `RuntimeException` or `IOException` while painting gives an empty result and `log.warn` with the exception class. Counts and decimals use the wording and format of `StatsEmbeds`; make its `count` and `decimal` reusable instead of copying them.

`README.md` says how to draw the background again: put three.js 0.170.0, the font and the logo beside `helmet.html`, the two headless Chromium commands with 1080 x 1920 for `fig.png` and `background.png`, then copy the PNG to the resources.

- [ ] **Step 4: Run step 2 again, expect PASS.** Open one painted card and compare it with the mockup.

- [ ] **Step 5: Commit** `feat(discord): draw the driver card`

---

### Task 4: Limit requests per member and share the flow

**Files:**
- Create: `discord/picks/PublicReplyLimit.java`, `discord/picks/PublicAnswers.java`
- Modify: `discord/picks/StatsInteractionHandler.java`
- Test: `PublicReplyLimitTest`, `PublicAnswersTest`, `StatsInteractionHandlerTest`

**Interfaces:**
- Produces:

```java
@Component class PublicReplyLimit {            // constructor: Clock
    String start(String userId);               // null when admitted, else the refusal text
    String startShare(String userId);
    void finish(String userId, boolean delivered);
    void finishShare(String userId, boolean delivered);
}
@Component class PublicAnswers {               // constructor: PublicWorkBudget, PublicReplyLimit
    record Answer(PickGatewayMessage.Embed embed, PickGatewayMessage.Image image, String shareId) { }
    void answer(PickGatewayInteraction event, PickGatewayReply reply, Supplier<Answer> work);
    void share(PickGatewayInteraction event, PickGatewayReply reply, Supplier<Answer> work);
}
```

- `StatsInteractionHandler(DriverStatsService, TeamStatsService, StatsSeasonService, SiteProfileLinks, PublicAnswers)` keeps parsing, computing and choices. Its slot, cooldown and `answer` code moves to `PublicAnswers`.

- [ ] **Step 1: Write the failing tests**

Texts, as constants in `PublicReplyLimit` and `PublicAnswers`:

```java
"Try again in " + seconds + (seconds == 1 ? " second." : " seconds.")   // rounded up, 1 to 10
"Your last request is still running."
"You shared an answer a moment ago. Try again in a minute."
"The bot is busy. Try again shortly."
"This answer could not be loaded. Try again shortly."
"No longer available"
```

`PublicReplyLimitTest`: admitted, then 10 seconds after `finish(…, true)`; at once after `finish(…, false)`; a second `start` while one runs; two members do not affect each other; a share right after an answer is admitted; a second share within 60 seconds is refused; `null` as user is refused; expired members leave the maps.

`PublicAnswersTest`:

- `givenAnswerWithImage_whenAnswering_thenSendEmbedImageAndShareButtonPrivately`
- `givenFailedLookup_whenAnswering_thenShowItEscapedAndAdmitTheNextRequest`
- `givenNoFreeWorker_whenAnswering_thenSayBusyAndAdmitTheNextRequest`
- `givenThrowingWork_whenAnswering_thenSayItFailedAndReleaseSlotAndMember`
- `givenRejectingPool_whenAnswering_thenReleaseSlotAndMember`
- `givenRunningRequest_whenTheSameMemberAsksAgain_thenRefuseWithoutTakingASlot`
- `givenShare_whenTheEntityIsGone_thenSayItOnlyPrivately`

Move the matching cases out of `StatsInteractionHandlerTest`; the rest of it stays green with the new constructor.

- [ ] **Step 2: Run, expect failures**

`./scripts/test-feedback.py unit 'PublicReplyLimitTest,PublicAnswersTest,StatsInteractionHandlerTest'`

- [ ] **Step 3: Implement**

Order: member limit, then `slots.tryAcquire()`, then `deferPrivate(operation, finished)`. `finished` releases slot and member exactly once. `delivered` is true only after the answer or the visible post went out. Refusals go through `reply.replyPrivate`. The limit methods are `synchronized` and drop expired entries on each call.

- [ ] **Step 4: Run step 2 again, expect PASS**

- [ ] **Step 5: Commit** `feat(discord): limit public answers per member`

---

### Task 5: Pictures in /stats

**Files:**
- Modify: `discord/picks/StatsInteractionHandler.java`, `discord/picks/StatsEmbeds.java`, `domain/service/TeamStatsService.java`
- Test: `StatsInteractionHandlerTest`, `TeamStatsServiceIT`

**Interfaces:**
- Consumes: `StoredTeamCards`, `DriverCardPainter`, `PublicAnswers.Answer`.
- Produces: `TeamStatsService.identify(String nameOption)` returning `record TeamRef(UUID id, String name)`, the chosen team without roll-up; throws `StatsLookupException` like `stats`. `StatsEmbeds.cardFooter(StoredCard card)`.

- [ ] **Step 1: Write the failing tests**

- `givenAlltimeForASubTeam_whenAnswering_thenShowItsOwnNewestCardAndShareTheSubTeam`: figures of the parent, `cards.newest(subTeam)`, share ID `ctc-stats:share:t:<sub team>:a:-`
- `givenSeasonScope_whenAnswering_thenShowTheCardOfThatSeasonOnly`: `cards.inSeason(team, season)`, never `newest`
- `givenCurrentScopeWithoutActiveSeason_whenAnswering_thenUseTheNewestCard`
- `givenTeamWithoutCard_whenAnswering_thenSendTheTextWithoutImageAndFooter`
- `givenTeamCard_whenAnswering_thenTheFooterNamesDateAndSeason`: `Card of 28 Dec 2026 · Season 5 - 2026`
- `givenDriver_whenAnswering_thenAttachThePaintedCard`: name `driver-card.png`, the text fields are unchanged; without a painted card the answer has no image
- `givenShareButtonFromBefore_whenClicking_thenItStillWorks`: a parent ID in an alltime button
- `TeamStatsServiceIT.givenSubTeam_whenIdentifying_thenReturnItInsteadOfTheParent`

- [ ] **Step 2: Run, expect failures**

`./scripts/test-feedback.py integration TeamStatsServiceIT --unit StatsInteractionHandlerTest`

- [ ] **Step 3: Implement**

Image names are `team-card.png` and `driver-card.png`. The footer date uses `d MMM yyyy` in `Locale.ENGLISH`; footers show no Markdown, so the title is not escaped. Read card and painting inside the `Supplier`, so they run on the worker.

- [ ] **Step 4: Run step 2 again, expect PASS**

- [ ] **Step 5: Commit** `feat(discord): show team and driver cards in /stats`

---

### Task 6: The /teamcard command

**Files:**
- Create: `discord/picks/TeamCardInteractionHandler.java`
- Modify: `discord/picks/PickGatewayDispatcher.java`, `discord/picks/PickGatewayConfiguration.java`, `discord/DiscordRestClient.java`, `admin/service/PrivatePicksAdminService.java`, `admin/controller/PrivatePicksController.java`, `templates/admin/private-picks.html`
- Test: `TeamCardInteractionHandlerTest`, `PickGatewayDispatcherTest`, `PickGatewayConfigurationTest`, `TeamCardGuildCommandRegistrationTest`, `PrivatePicksAdminServiceTest`, `PrivatePicksControllerTest`

**Interfaces:**
- Consumes: `TeamStatsService.identify`, `StoredTeamCards`, `PublicAnswers`, `SiteProfileLinks.team(teamId, seasonId)`, `StatsEmbeds.cardFooter`.
- Produces: `TeamCardInteractionHandler.SHARE = "ctc-teamcard:share:"`, `DiscordRestClient.registerTeamCardGuildCommand(applicationId, guildId)`, `PrivatePicksAdminService.registerTeamCardCommand()`, `POST /admin/discord-config/picks/register-teamcard-command`.

- [ ] **Step 1: Write the failing tests**

`TeamCardGuildCommandRegistrationTest`, strict JSON:

```json
{"type":1,"name":"teamcard","description":"The current card of a team","options":[
  {"type":3,"name":"name","description":"Team name or short name","required":true,"autocomplete":true}]}
```

`TeamCardInteractionHandlerTest`:

- `givenTeamWithCard_whenAsking_thenAnswerWithNameSeasonLinkFooterAndPicture`: title the escaped team name, description the escaped season title, no fields, share ID `SHARE + seasonTeamId`
- `givenKnownTeamWithoutCard_whenAsking_thenSay`: `No team card yet for Test Alpha.`
- `givenUnknownName_whenAsking_thenSay`: `No team found`
- `givenShare_whenClicking_thenPostTheCardOfThatSeasonTeam`, `givenShareForAMissingCard_whenClicking_thenSayNoLongerAvailable`, `givenMalformedShareId_whenClicking_thenAnswerPrivatelyWithoutWork`
- `givenAutocomplete_whenTyping_thenOfferOnlyTeamsWithACard`; a failure gives no choices

Dispatcher and configuration: `teamcard` is routed as command, autocomplete and button; it follows the stats switch and not the picks switch; during a restore it says "Team cards are unavailable during maintenance."; `picks`, `lineup`, `roster` and `incidents` behave as before.

Admin: the button "Register /teamcard for this guild" calls the service; the success text is "Team card command registered for the configured server.", the failure text "The team card command could not be registered. Retry when Discord is available."

- [ ] **Step 2: Run, expect failures**

`./scripts/test-feedback.py unit 'TeamCard*Test,PickGateway*Test,PrivatePicks*Test'`

- [ ] **Step 3: Implement**

Follow `/stats` in each file. Extend the sentence about public commands on the page: "/stats and /teamcard are public in every channel and need no binding."

- [ ] **Step 4: Run step 2 again, expect PASS**

- [ ] **Step 5: Commit** `feat(discord): add the /teamcard command`

---

### Task 7: Guard, documentation and a run in the simulation

**Files:**
- Create: `src/test/java/org/ctc/discord/PublicCardsRenderNothingTest.java`
- Modify: `.claude/rules/discord.md` ("Public /stats"), `README.md`, `docs/operations/discord-integration.md`, `docs/superpowers/specs/2026-11-15-discord-stats-command-design.md` (note at "Rendered image answers"), GitHub wiki

- [ ] **Step 1: Write the guard test**

`givenPublicHandlers_whenReadingTheirSources_thenNoneCanRenderATeamCard`: the sources of `StatsInteractionHandler`, `TeamCardInteractionHandler`, `PublicAnswers`, `StoredTeamCards` and `DriverCardPainter` contain none of `generateCard`, `cardBefore`, `cardsBefore`, `cardsAfter`, `renderAhead`, `TeamCardRenderer`, `SandboxedHtmlRenderer`. Add one of the names on purpose, see it fail, and restore the file from a stash snapshot.

- [ ] **Step 2: Update the documentation**

The rule names the limits, the choice of the card, the live text beside the stored card, and that the bot never renders. The operations guide says: generate the cards of each archived season once with "generate all", those of the active season after each matchday, then register `/teamcard`. The wiki change goes out only with the release.

- [ ] **Step 3: Check it in the simulation**

Start the stack with `sim/ctc-sim.sh`, generate the cards of one season, then run in the stand-in: `/stats team`, `/stats driver`, `/teamcard`, a share, and two requests in a row. Expected: pictures appear privately and after the share in the channel, the second request names the seconds. This also proves font and Java 2D in the runtime image. Screenshots go to `.screenshots/`. Look at `/admin/discord-config/picks` in desktop and mobile width.

- [ ] **Step 4: Run the tests of all tasks once more**

`./scripts/test-feedback.py unit 'PickGateway*Test,Public*Test,Stats*Test,TeamCard*Test,DriverCardPainterTest,PrivatePicks*Test'` and `python3 -B -m unittest discover -s sim/tests`, one after the other.

- [ ] **Step 5: Commit** `docs(discord): describe the cards of /stats and /teamcard`

## Rollout, by the owner

1. Merge and release, then deploy when you decide to.
2. Generate the cards of each archived season once.
3. Press "Register /teamcard" on the private picks page. `/stats` needs no new registration, because its command JSON stays the same.
