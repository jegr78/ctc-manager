# Matchday simulation and walkthrough film

Status: approved by the owner on 2026-12-06. Decisions of the owner on 2026-12-06: approach 1, Playwright wherever a page exists, graphic from the draft at race end, two incidents (no further action, and a 5-second penalty that costs one position).

## Intent

CTC has many tests, each covering one station: picks, publication, lineups, scoring, racecast,
incidents. No test plays one matchday from the first admin click to the final published result,
so nothing checks that the stations fit together and that a number survives every hand-off.

The matchday simulation plays one complete regular-season match through the real pages and
services and checks the whole chain. It is mainly an acceptance tool for the owner. Recording it
produces a walkthrough film that admins, teams and drivers can watch as a guide; the film is a
by-product, not the goal.

## Goals

- One command plays the full matchday below against a dedicated CTC instance and the racecast
  event simulation, and fails on the first step whose expected state does not appear.
- Every action a person takes in a browser is taken through that browser with Playwright: CTC
  admin pages, the Discord view of teams and admins, racecast's Race Control desk, Director Panel,
  Control Center, HUD, tower and public timing.
- Only what a machine does in reality is injected directly: GT7 telemetry from the drivers'
  senders and the lobby events of the host's game.
- The run checks consistency across stations: the approved pick equals the published settings,
  the confirmed lineups equal the drivers racecast scores, the live widget's final score equals the
  provisional score, and the final published result equals the provisional score after the
  stewards' ruling.
- Graphics are rendered from the draft after its commit, never inside racecast's request, because
  rendering can exceed racecast's 5 s timeout. racecast asks for the result status by itself (see
  "Provisional scores graphic on air"), so the graphic arrives without anyone pressing a button.
- A record run produces a film with chapters and captions, using racecast's existing recorder and
  renderer.
- The run is repeatable: it starts from an empty database and an empty Discord stand-in every time.

## Non-goals

- Real Discord. The simulation never connects to discord.com or to the Playground guild. Real
  Discord stays covered by the existing real-format tests and by an occasional manual pass in the
  Playground guild.
- Running in the normal CI. Like racecast's film, it is a maintainer run on the Mac.
- Spoken commentary, real race footage, real league data.
- Replacing any existing test.

## Anti-goals

- Driving real Discord user accounts by script. This breaks Discord's terms and the next client
  update.
- A Discord stand-in or simulation adapter that can become active in `prod`, `docker` or the box
  deployment.
- Steps that set state through the database or a test-only shortcut where a page or command
  exists. A shortcut would let the simulation pass where a person would fail.
- A green run while a number differs between two stations.

## The matchday

A regular-season match, single leg, 6 vs 6, between two `Test-`prefixed teams in a synthetic
season. The season is created through the admin pages: teams, at least six drivers each, a frozen
category pool, the lobby rules profile CTC_2027, `lineupSize` 6.

Before race day:

1. Admin creates the match's Discord channel from the match page.
2. Home team opens `/picks` in its private team channel and submits a pick through the dialogs.
3. Admin reviews the pick on the picks management page, approves it and publishes it (settings,
   lobby settings and match preview).
4. Admin publishes the matchday settings (graphic and announcement).
5. On race day both teams submit their lineups with `/lineup`.
6. Admin applies both lineups.

The match, in racecast:

7. The host opens the lobby. The broadcast loads the league event for the match reference.
8. Twelve drivers join and drive practice laps.
9. Each driver starts the telemetry sender. Race Control approves each one and assigns it to the
   right driver and team.
10. The host starts qualifying. Drivers set times; live timing, tower and the live-score widget
    update.
11. Qualifying ends. The qualifying result and starting order are shown.
12. The host starts the race. Live timing, tower and widget update throughout; drivers pit and
    change tyres.
13. The race ends. The final classification and the widget with the provisional score are shown,
    and the CTC provisional scores graphic goes on air.
14. The host closes the lobby.

After the race:

15. Admin reviews racecast's result draft in CTC and saves it, then publishes the provisional
    scores to Discord.
16. The teams file two incident reports with `/incidents` before the deadline.
17. The stewards decide both cases on the case pages and publish the rulings to the incident
    threads:
    - Case 1: no further action.
    - Case 2: 5-second time penalty for forcing another driver off the track. The race is scripted
      so that the penalised driver finishes less than 5 seconds ahead of the next car, so the
      penalty costs one position.
18. Admin applies case 2 in the leg's results editor by moving the penalised driver one position
    back, saves, and publishes the final match result to Discord. Provisional and final scores
    differ by exactly that position swap.

## Approaches

The owner chose approach 1.

1. **Discord simulated at its boundary, everything else real (chosen).** CTC runs unchanged except
   for two simulation-only seams: its Discord REST base URL points at a Discord stand-in, and a
   simulation transport replaces JDA behind the existing transport-neutral Gateway ports. The
   stand-in renders a Discord-like web view in which Playwright plays team members and admins.
   Fully automatic and repeatable; it does not prove the real Discord connection.
2. **Hybrid with the real Playground guild.** Admin steps and bot posts go to the real guild,
   team dialogs are done by hand. Most realistic, not repeatable, weak as an acceptance tool.
3. **Scripted Discord user accounts.** Ruled out (anti-goals).

For the engine, racecast's event simulation was chosen over a new CTC harness. It already has the
scenario format, simulated drivers and senders, pit stops, page recording and the film renderer.
The league-service fake it uses today is replaced by the CTC instance for this scenario.

## Design

### Decided after the builder check

- Schedule: no simulated clock. The scenario sets the CTC race start about 65 minutes ahead through
  the admin pages, so lineups are submitted before their deadline (one hour before the start) while
  racecast runs the race at once. The admin confirms the incident deadline a few minutes after the
  race and the run waits for it in real time; the film compresses the wait. Incident delivery and
  its due worker are enabled under `sim`.
- Catalog: once, with GT7 access, the real GT7 Sync pages fill a fresh simulation instance and its
  backup is exported to a local catalog archive. Every run restores that archive through the admin
  backup import page and works offline from there. This needs no GT7 stand-in and no change to the
  hard-coded GT7 sources.
- Profile: `docker,sim` reuses the existing authenticated chain. The simulation code ships in the
  image; `sim` refuses to start unless the Discord REST base and every allowed Discord host are
  loopback or the stand-in inside the simulation's own Compose network.
- Discord links and webhooks: under `sim` the Discord configuration form accepts loopback webhook
  URLs. The hard-coded `discord.com` links stay unchanged, because they are part of immutable
  content and fingerprints; the browsers block every request leaving the machine.
- Versions: the one command lives in racecast and builds CTC from a local ctc-manager checkout.

### Parts

| Part | Repository | Role |
|---|---|---|
| CTC simulation instance | ctc-manager | The released image (or a local build) in its own Compose project, profile `sim`, empty MariaDB, authenticated admin, outbound policy allowing only the stand-in |
| Discord stand-in | ctc-manager (tooling) | Accepts the REST calls CTC makes (channels, permission overwrites, messages, webhooks, threads, attachments, interaction responses), keeps them in memory and serves the Discord view |
| Simulation Gateway transport | ctc-manager (`sim` profile only) | Implements the transport-neutral Gateway ports; receives slash commands, components and modal submits from the stand-in and returns CTC's replies to it |
| CTC roles in the scenario engine | gt-racing-broadcast | Page roles for CTC admin, Discord view per actor (home team, away team, admin, steward) and steps for the actions above |
| Matchday scenario | gt-racing-broadcast | One TOML scenario with chapters, captions and expectations for steps 1 to 17 |
| Sprint lobby support | gt-racing-broadcast | Twelve individual drivers in one lobby, qualifying laps from telemetry, pit stops with tyre changes, if the event simulation lacks any of these |

### Discord view

A single-page web view in Discord's layout: server and channel list, messages with embeds and
attachments, ephemeral replies visible only to their actor, buttons, select menus and modals. One
browser context per actor, so each sees only what Discord would show them. Playwright types the
slash command, picks from the menus, fills the modals and presses the buttons. The view renders
the bot's real payloads; it invents no content.

### Consistency checks

Besides each step's own expectation, the run asserts the chain:

- approved pick revision = stored race setup = published settings and lobby graphics' content,
- confirmed lineups = drivers the live score attributes = drivers in the result draft,
- final live-score widget value = provisional score of the saved draft = provisional graphic,
- final score = provisional score recalculated with the one position swap of case 2 = published
  final result, and provisional and final scores differ,
- case 1 changes nothing,
- every Discord message the stand-in received belongs to the expected channel; no request left
  the machine.

### Film

The record run uses racecast's recorder and `build-event-video.py`. The film's chapters follow the
three parts: before race day, the match, after the race. The Discord view and CTC admin pages are
views like the Director Panel; the program view shows the broadcast. Output lands under racecast's
`runtime/event-video/`.

### Provisional scores graphic on air

The contract's `ResultStatus.graphic_url` lets racecast put a league graphic on air. When the
result call arrives, CTC renders the provisional scores graphic from the draft at once and answers
with its URL, served from the key-authenticated racecast path. Race Control has assigned every
driver by the start of qualifying, so every classified name matches a lineup driver exactly. A draft
with any unmatched or out-of-lineup name gets no graphic (no `graphic_url`), so nothing incomplete
goes on air. This is a product change in CTC and also benefits real broadcasts.

CTC renders the graphic after the draft's commit, outside racecast's request, and delivers its URL
through the result status. racecast follows up by itself: while its last answer for a race is
`pending` or carries no `graphic_url`, it repeats `GET /v1/result` every 5 seconds, and stops once
the status is `stored` with a graphic, or after 15 minutes. The graphic is therefore ready about
5 to 10 seconds after the finish, and the Director takes it on air like any other league graphic;
racecast still never puts a league graphic on air by itself. The same follow-up shows "Stored in
CTC Manager" without a click once the admin saves the result. The contract gains the statement that
a later status answer may add `graphic_url` and that racecast asks again for it. The follow-up is
part of the racecast plan.

### Time penalties

CTC stores finishing positions, not race times, and has no time-penalty model. A time penalty is
applied as the position change it causes, through the existing results editor. The ruling text
names the penalty; the admin's edit carries the consequence.

## Constraints

- CTC rules apply: Spring-native clients, `@Tag` routing, given/when/then names, 82% coverage,
  no comment pollution, CLAUDE.md, README and Wiki updated with every feature.
- The `sim` profile must fail startup unless the Discord base URL and every webhook host are
  loopback or the stand-in in the simulation's own Compose network, and must never be combinable
  with `prod`.
- racecast rules apply in its repository (its CLAUDE.md, tools/CLAUDE.md, the event-sim
  conventions).
- The simulation runs on the Mac and must not touch the bot lab (`~/.ctc-manager-test`), the box
  or the Playground guild.

## Left to the builder

- The exact set of Discord REST routes and component kinds the stand-in needs, taken from what
  CTC actually calls.
- Whether the simulation transport lives beside the JDA adapter or in a separate package.
- Fixture creation details, as long as they go through the admin pages.
- Timings, chapter boundaries and caption wording.
