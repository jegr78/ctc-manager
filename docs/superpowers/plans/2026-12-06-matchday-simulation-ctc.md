# Matchday simulation, CTC side: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give CTC everything the matchday simulation needs on its side: the provisional graphic for racecast's result answer, a `sim` profile that can only talk to loopback stand-ins, a simulation Gateway transport, a Discord stand-in with a Discord-like view, and a one-command simulation instance.

**Architecture:** Product changes stay behind existing seams: `ResultStatus` gains the contract's `graphic_url`, `PickGatewayTransport` gets a second implementation selected only under `sim`, and the webhook URL rule reads the configured allowed hosts. The Discord stand-in is Python tooling under `sim/` that implements the REST routes CTC calls, forwards interactions to CTC's simulation transport and serves the view Playwright drives. A second plan (racecast repository) adds the scenario, the CTC page roles and the sprint lobby, and is written after this one lands.

**Tech Stack:** Java 25, Spring Boot 4, Thymeleaf, Playwright (graphics), Python 3 stdlib (stand-in), Docker Compose.

**Spec:** `docs/superpowers/specs/2026-12-06-matchday-simulation-design.md`

## Global Constraints

- CLAUDE.md applies: Spring-native clients, `@Tag("integration")` on every `*IT`, given/when/then test names, no comment pollution, 82% line coverage, Checkstyle unused imports, SpotBugs (records copy collections and hold no entities), `LogSanitizer` for external values in logs.
- `sim` must refuse to start unless `app.discord.base-url` and every entry of `app.discord.allowed-hosts` resolve to loopback or to the stand-in inside the simulation's own Compose network, and must refuse to start together with the `prod` profile.
- The simulation transport and the stand-in callback route exist only under `sim`; no bean, route or relaxed check of this plan is active under `prod`, `docker` without `sim`, `dev` or `local`.
- Hard-coded `https://discord.com/channels/...` links and immutable disclosure content stay unchanged.
- The racecast contract (`gt-racing-broadcast/src/docs/design/league-service.openapi.yaml`): `graphic_url` is a PNG up to 4 MB on the service URL's own scheme, host and port; racecast fetches it with the same Bearer key; its POST has a 5 s socket timeout.
- Focused checks only through `./scripts/test-feedback.py`; full verification is CI.
- Every feature updates CLAUDE.md, README and the Wiki.

## Review Focus

- A result resend while a graphic for the previous revision is rendering: the status must never pair a revision with another revision's graphic. Pinned in Task 1.
- A draft with one unmatched or out-of-lineup name: no `graphic_url` at all, not a graphic with a missing row. Pinned in Task 1.
- A `graphic_url` fetch without a key, with another profile's revoked key, or for an unknown draft: 401/404 with the `{"v":1,"error":...}` body, never the PNG. Pinned in Task 1.
- `sim` combined with a public Discord base URL, a `discord.com` allowed host, or `prod`: startup fails with a message naming the offending property. Pinned in Task 2.
- A stand-in interaction for a user the stand-in's guild does not know, or a modal submit for an expired continuation: CTC answers through its normal private refusal, the stand-in shows it, nothing crashes. Pinned in Task 3 and Task 4.

---

### Task 1: Provisional scores graphic in racecast's result answer

**Files:**
- Modify: `src/main/java/org/ctc/racecast/api/ResultStatus.java`
- Modify: `src/main/java/org/ctc/admin/service/ProvisionalScoresGraphicService.java`
- Create: `src/main/java/org/ctc/racecast/RacecastResultGraphics.java`
- Modify: `src/main/java/org/ctc/racecast/RacecastResultService.java`
- Modify: `src/main/java/org/ctc/racecast/web/RacecastController.java`
- Test: `src/test/java/org/ctc/racecast/RacecastResultGraphicsIT.java`, `src/test/java/org/ctc/racecast/RacecastResultControllerIT.java`

**Interfaces:**
- Produces: `ResultStatus(int v, String status, String message, String link, @JsonProperty("graphic_url") String graphicUrl)`, `withLink(String)` keeps the graphic, `withGraphicUrl(String)`.
- Produces: `ProvisionalScoresGraphicService.generateProvisional(Race race, int raceIndex, List<RaceResult> results): byte[]`; the existing `generateProvisional(Race, int)` delegates with `race.getResults()`.
- Produces: `RacecastResultGraphics.render(UUID draftId, int revision)` (called after the draft commit, renders on a bounded single-thread executor, writes `uploads/racecast/<draftId>-r<revision>.png` only when every classified row matched a lineup driver exactly) and `Optional<Path> graphic(UUID draftId, int revision)`.
- Produces: `GET /racecast/v1/graphic/{draftId}/{revision}.png` (Bearer key, `image/png`), linked as an absolute URL in `ResultStatus.graphicUrl` once the file exists and the draft is still at that revision.
- Contract: add to `league-service.openapi.yaml` (racecast repository, part of the racecast plan) that a later `GET /v1/result` answer may add `graphic_url`; CTC's spec copy states the same.

- [ ] **Step 1: Write the failing tests** in `RacecastResultGraphicsIT` (`@Tag("integration")`, dev profile, `TestHelper.createFullSeasonFixture("Test_RcGraphic")`, screenshotter replaced by a bean returning fixed PNG bytes):
  - `givenFullyMatchedDraft_whenRendering_thenStatusCarriesTheGraphicOfThatRevision`: receive, render, `results.status(ref, race).orElseThrow().graphicUrl()` ends with `/racecast/v1/graphic/<draftId>/1.png`.
  - `givenDraftWithUnmatchedName_whenRendering_thenNoGraphic`: `graphicUrl()` is null and no file exists.
  - `givenResendDuringRender_whenAskingStatus_thenNoGraphicOfTheOldRevision`: render revision 1, receive again, status `graphicUrl()` is null until revision 2 renders.
  - `givenDraftRows_whenBuildingTheGraphic_thenTeamTotalsEqualTheLiveScore`: the context's home/away totals equal `ScoringService.provisionalLegTotals` for the same rows.
- In `RacecastResultControllerIT`: `givenRenderedGraphic_whenFetchingWithKey_thenPng`, `givenNoKeyOrUnknownDraft_whenFetchingGraphic_thenJsonError` (401 `unauthorized`, 404 with the existing error body).

- [ ] **Step 2: Run them and see them fail**
  Run: `./scripts/test-feedback.py integration 'RacecastResultGraphicsIT,RacecastResultControllerIT' --unit RacecastTextTest`
  Expected: compilation failure on `graphicUrl()`, then assertion failures.

- [ ] **Step 3: Implement** the interfaces above. Rendering runs after commit (`TransactionSynchronization.afterCommit` from `receive`), never inside the request, because Playwright can exceed racecast's 5 s timeout. The graphic is built from transient `RaceResult`s like `RacecastLiveService` builds them (positions, remembered qualifying, fastest lap). The PNG route lives in `RacecastController` behind the existing key filter; `RacecastSecurityConfig` needs no change because it covers `/racecast/**`. The POST answer usually carries no graphic yet; racecast's automatic status follow-up (racecast plan) fetches it from `GET /racecast/v1/result` once rendered, so the GET must report `graphicUrl` as soon as the file exists.

- [ ] **Step 4: Run them and see them pass**; falsify the unmatched-name guard (render anyway) and see `givenDraftWithUnmatchedName…` fail on its assertion; restore from `git stash create`.

- [ ] **Step 5: Docs and commit.** CLAUDE.md racecast bullet (graphic route, after-commit render, no graphic with unmatched names), spec of the league service, README, Wiki page `racecast.md`. Commit `feat(racecast): send the provisional scores graphic with the result status`.

### Task 2: The `sim` profile and its guard

**Files:**
- Create: `src/main/resources/application-sim.yml`
- Create: `src/main/java/org/ctc/sim/SimulationProfileGuard.java`
- Create: `src/main/java/org/ctc/discord/dto/DiscordWebhookUrl.java` (constraint), `DiscordWebhookUrlValidator.java`
- Modify: `src/main/java/org/ctc/discord/dto/DiscordConfigForm.java` (replace the webhook `@Pattern` by `@DiscordWebhookUrl`)
- Test: `src/test/java/org/ctc/sim/SimulationProfileGuardTest.java`, `src/test/java/org/ctc/discord/dto/DiscordWebhookUrlValidatorTest.java`

**Interfaces:**
- Produces: profile `sim`, used as `docker,sim`. `application-sim.yml` sets `app.discord.base-url: http://discord-standin:8790/api/v10`, `app.discord.allowed-hosts: discord-standin`, gateway, lineups and incident delivery enabled (`app.discord.incidents.delivery-enabled: true`), `ctc.site.include-test-seasons: true`.
- Produces: `SimulationProfileGuard` (`@Profile("sim")`, fails in `@PostConstruct`) with `static List<String> problems(Environment env, Function<String, InetAddress[]> resolver)`; each problem names the property.
- Produces: `@DiscordWebhookUrl` accepting an empty string or `https?://<allowed host>(:port)?(/api)?(/v\d+)?/webhooks/\d+/[A-Za-z0-9_-]+`, `https` required unless the host is loopback; allowed hosts from `DiscordHostValidator`. Under the default `discord.com` setting, accepted URLs equal today's pattern (`discord.com`, `discordapp.com`).

- [ ] **Step 1: Write the failing tests**
  - `SimulationProfileGuardTest`: `givenLoopbackOrStandinHosts_whenChecking_thenNoProblems`; `givenPublicBaseUrl_whenChecking_thenNamesAppDiscordBaseUrl`; `givenDiscordComAllowed_whenChecking_thenNamesAllowedHosts`; `givenProdActive_whenChecking_thenRefusesProd`.
  - `DiscordWebhookUrlValidatorTest`: today's accepted and rejected examples from the old pattern keep their result under `discord.com`; `http://discord-standin:8790/api/webhooks/1/abc` is accepted only when that host is allowed and loopback.

- [ ] **Step 2: Run and see them fail**
  Run: `./scripts/test-feedback.py unit 'SimulationProfileGuardTest,DiscordWebhookUrlValidatorTest'`

- [ ] **Step 3: Implement.** A host counts as allowed when it resolves to loopback or to a private address of the simulation's own Compose network (`app.sim.standin-host`); any public address, `discord.com` or `discordapp.com` is a problem.

- [ ] **Step 4: Run and see them pass**, falsify the `prod` check, restore.

- [ ] **Step 5: Commit** `feat(sim): add a simulation profile limited to loopback Discord stand-ins` with the CLAUDE.md profile list updated.

### Task 3: Simulation Gateway transport

**Files:**
- Create: `src/main/java/org/ctc/sim/SimulationGatewayTransport.java`, `SimulationGatewayResponse.java`, `SimulationInteractionController.java`, `SimulationInteraction.java` (request record), `SimulationReply.java` (sealed reply records)
- Modify: `src/main/java/org/ctc/discord/picks/PickGatewayConfiguration.java` (JDA bean `@Profile("!sim")`)
- Test: `src/test/java/org/ctc/sim/SimulationGatewayResponseTest.java`, `src/test/java/org/ctc/sim/SimulationInteractionControllerIT.java`

**Interfaces:**
- Consumes: `PickGatewayTransport`, `PickGatewayInteraction`, `PickGatewayResponse`, `PickGatewayMessage`, `PickGatewayModal` (unchanged).
- Produces: `POST /sim/discord/interactions` (`sim` only, loopback or Compose network only, no admin auth, CSRF ignored for this path only) taking `SimulationInteraction(String id, String guildId, String channelId, String userId, String userName, PickGatewayInteraction.Kind kind, String action, Map<String,List<String>> values, String subcommand, String focused)` and answering within 3 s with the first reply: `SimulationReply.Deferred`, `Private(PickGatewayMessage)`, `Modal(PickGatewayModal)` or `Choices(List<Option>)`.
- Produces: continuation replies and visible posts are sent to the stand-in at `POST {app.sim.standin-url}/sim/interactions/{id}/followups` with `{"visibility":"private"|"channel","message":...}` through a `RestClient`.

- [ ] **Step 1: Write the failing tests**
  - `SimulationGatewayResponseTest`: `whenDeferredThenRepliedTwice_thenBothFollowupsPostedInOrder`; `whenOpeningModal_thenFirstReplyIsTheModal`; `whenNoAnswerWithin3s_thenDeferredIsReturned`.
  - `SimulationInteractionControllerIT` (`@Tag("integration")`, profiles `dev,sim` with a WireMock stand-in): `givenStatsCommand_whenPosting_thenPrivateEmbedReturned`; `givenUnknownUser_whenPostingPicks_thenPrivateRefusalReturned`; `givenNonSimProfile_whenPosting_thenRouteAbsent` (404 under `dev`).

- [ ] **Step 2: Run and see them fail**
  Run: `./scripts/test-feedback.py integration 'SimulationInteractionControllerIT' --unit SimulationGatewayResponseTest`

- [ ] **Step 3: Implement.** `connect` stores the receiver and reports `CONNECTED`; the controller builds a `PickGatewayInteraction` with `Instant.now(clock)` and a `SimulationGatewayResponse`, hands it to the receiver and waits on the first reply future. Messages are serialized from the existing records; nothing in the handlers changes.

- [ ] **Step 4: Run and see them pass**, falsify the profile gate, restore.

- [ ] **Step 5: Commit** `feat(sim): drive the Discord Gateway handlers from a simulation transport`.

### Task 4: Discord stand-in and its view

**Files:**
- Create: `sim/discord_standin/server.py` (stdlib HTTP server), `sim/discord_standin/state.py` (in-memory guild), `sim/discord_standin/view/index.html`, `view.js`, `view.css`
- Create: `sim/discord_standin/guild.json` (synthetic guild: roles, channels, members for admin, two team managers, twelve drivers, two stewards)
- Create: `sim/tests/test_discord_standin.py` (unittest)
- Create: `src/test/java/org/ctc/build/SimulationToolsTest.java` (runs `python3 -m unittest discover sim/tests`, untagged unit test like `ReleaseScriptsTest`)

**Interfaces:**
- Consumes: Task 3's `POST /sim/discord/interactions` and followup route.
- Produces: the REST routes CTC calls, at `/api/v10`: `GET /users/@me`, `GET /guilds/{g}`, `/guilds/{g}/roles`, `/guilds/{g}/channels` (GET, POST), `/guilds/{g}/emojis`, `/guilds/{g}/members/{u}`, `/guilds/{g}/threads/active`, `GET|PATCH /channels/{c}`, `PUT /channels/{c}/permissions/{r}`, `GET|POST /channels/{c}/messages`, `GET|PATCH /channels/{c}/messages/{m}`, `POST /channels/{c}/messages/{m}/threads`, `POST /channels/{c}/threads`, `GET /channels/{c}/threads/archived/public`, `POST /channels/{c}/webhooks`, `POST /applications/{a}/guilds/{g}/commands`, `POST /webhooks/{id}/{token}` (with `wait` and multipart attachments).
- Produces: the view at `/view?as=<memberId>`: channel list filtered by the member's permission overwrites, messages with embeds and attachments, ephemeral replies only for their actor, a command box that offers the registered commands, buttons, selects and modals. Stable test ids: `data-testid="channel-<name>"`, `message`, `command-input`, `component-<customId>`, `modal-submit`.
- Produces: `GET /sim/log` (every request CTC made, for the run's assertions) and `POST /sim/reset`.

- [ ] **Step 1: Write the failing tests** in `test_discord_standin.py`: a created channel with a denied `@everyone` overwrite is invisible to a non-member in `/view` data; a webhook post with an attachment is stored and served; an interaction from the view reaches a fake CTC and its private reply is visible only to that member; `/sim/log` lists every call in order.
- [ ] **Step 2: Run and see them fail:** `python3 -m unittest discover sim/tests`
- [ ] **Step 3: Implement.** The view renders payloads with `textContent` only. Snowflakes are generated deterministically from a counter so runs compare.
- [ ] **Step 4: Run and see them pass**, then `./scripts/test-feedback.py unit SimulationToolsTest`.
- [ ] **Step 5: Commit** `feat(sim): add a Discord stand-in with a Discord-like view`.

### Task 5: One-command simulation instance

**Files:**
- Create: `sim/compose.yaml` (project `ctc-sim`: app built from the local checkout with profiles `docker,sim`, MariaDB, `discord-standin`; app on `127.0.0.1:9096`, stand-in on `127.0.0.1:8790`, no other published ports)
- Create: `sim/ctc-sim.sh` (`up`, `down`, `reset`, `seed-catalog`, `status`, `password`)
- Create: `sim/README.md`
- Test: `sim/tests/test_ctc_sim_script.py`

**Interfaces:**
- Produces for the racecast plan: `sim/ctc-sim.sh up` returns once `/readyz` answers; `reset` drops the database and the stand-in state; `seed-catalog` runs once with GT7 access, syncs cars and tracks with images through the GT7 Sync pages, exports a backup archive to `~/.ctc-sim/catalog-seed.zip`; each run restores that archive through the admin backup import page, then builds the season through the pages. Admin credentials in `~/.ctc-sim/secrets/`.

- [ ] **Step 1: Failing test:** the script refuses `up` when port 9096 or 8790 is taken by another project and never touches `ctc-manager-test` or `ctc-manager` Compose projects.
- [ ] **Step 2–4:** run red, implement, run green; then a manual `sim/ctc-sim.sh up && sim/ctc-sim.sh status` on the Mac.
- [ ] **Step 5: Commit** `feat(sim): start a local simulation instance with one command`, README and Wiki page "Matchday simulation" (how to start, what it never touches).

---

## After this plan

The racecast plan (written in gt-racing-broadcast, following its CLAUDE.md) adds: the CTC page roles and Discord-view roles, the sprint lobby (twelve individual senders, qualifying laps from telemetry, pit stops with tyre changes), the matchday scenario with the consistency checks of the spec, and the film chapters. It also adds racecast's automatic result-status follow-up (every 5 s while the last answer is `pending` or has no `graphic_url`, until `stored` with a graphic or 15 minutes) and the matching contract sentence. It consumes Task 1's graphic through that follow-up, Task 3's interaction route only through the stand-in view, Task 4's view test ids and `/sim/log`, and Task 5's `ctc-sim.sh`.
