# Command guide videos implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One command records and renders the video guides for `/lineup`, `/picks` and `/incidents` from the simulated Discord.

**Architecture:** CTC runs under `docker,sim` with a clock that can be set. The Discord stand-in gets a second, Discord-like page and its own guild file. A Python recorder plays a guide script in that page, stores sharp stills with cursor and element positions, and a renderer turns them into an MP4 without a new run.

**Tech Stack:** Java 25 / Spring Boot (clock only), Python 3 standard library plus Playwright, ffmpeg.

**Spec:** `docs/superpowers/specs/2026-12-29-command-guide-videos-design.md`

## Global Constraints

- Every bot message on screen is what CTC sent. Only people's chat messages are scripted.
- `/view`, `guild.json` and every existing test ID stay as they are; racecast's film uses them.
- The clock can be set only under the profile `sim`. Without a call it follows the real time.
- No real team, driver, logo or PSN ID of the league. No logo or file of Discord.
- Videos: English, 1920×1080, 30 fps, H.264, two to three minutes, captions in the picture, no sound.
- Bot name "CTC Manager App", avatar the CTC lightning logo, label "APP".
- Filmed match: matchday 1, Saturday 20 March 2027, 19:00 UK time. Pick deadline Friday 5 March 2027, 22:00 Berlin.
- Times shown: `/picks` 28 February 2027, `/lineup` 18 March 2027, `/incidents` 20 March 2027 in the evening, then after 21 March 2027, 19:00 UK.
- Python Playwright and its browser live in `~/.ctc-sim/guides/`, never in the shared browser cache, the app image or the app's dependencies.
- Results live in `~/.ctc-sim/guides/<name>/`, never in the repository.
- Python tests run without Playwright in CI (`SimulationToolsTest`, 60 seconds for all of `sim/tests`); tests that need it skip themselves.
- Project rules: `@Tag("integration")` on ITs, given/when/then names, minimal comments, no phase or task references in code.

## Review Focus

1. A guide recorded alone, not after the others: its preparation must create the state it needs (Task 7, `test_given_any_single_guide_then_its_preparation_starts_from_the_season`).
2. An answer that arrives late or a dialog that says something else: the run stops with the step's name and a screenshot, and no video is rendered (Task 5).
3. A recording after 20 March 2027: the first clock call goes back in time (Task 1).
4. A catalog without a car for a pool category, or without the environment data: the setup stops before the recording (Task 4).
5. An aborted run: `ctc-sim` is stopped and half-written results do not look finished (Task 7).

## Files

| File | Responsibility |
|---|---|
| `src/main/java/org/ctc/sim/SimulationClock.java` | The movable clock |
| `src/main/java/org/ctc/sim/SimulationClockController.java` | `POST /sim/clock` |
| `sim/discord_standin/state.py`, `server.py` | Guild file, message time, clock relay, chat messages, `/guide` |
| `sim/discord_standin/guild-guides.json` | Server, roles, members and channels of the guides |
| `sim/discord_standin/view/guide.{html,css,js}` | The Discord-like page |
| `sim/guides/season.py` | The season as data |
| `sim/guides/admin.py` | Builds the season through CTC's admin pages |
| `sim/guides/script.py` | Steps, captions and chapters of a guide |
| `sim/guides/recorder.py` | Plays a script and writes the take |
| `sim/guides/timeline.py` | Take → timed shots, chapters, SRT |
| `sim/guides/render.py`, `stage.html` | Timeline → frames → MP4, contact sheet, thumbnail |
| `sim/guides/lineup.py`, `picks.py`, `incidents.py` | The three guides |
| `sim/guides/guide.sh`, `requirements.txt` | The command and its environment |

Pull request 1 holds Tasks 1 to 3, pull request 2 Tasks 4 to 7, pull request 3 Tasks 8 and 9.

---

### Task 1: Movable clock under `sim`

**Files:** Create `SimulationClock.java`, `SimulationClockController.java`; Test `SimulationClockTest.java`, extend `SimulationInteractionControllerIT`, `SimulationRouteAbsentIT`.

**Interfaces, produces:** `@Component @Profile("sim") @Primary class SimulationClock extends Clock` with `void set(Instant target)`; `POST /sim/clock` with `{"instant": "<ISO-8601>"}` answers 200 `{"instant": ...}`, 400 without a valid instant, 409 for going back.

- [ ] Tests: `givenNoCall_whenReading_thenItFollowsTheRealTime`; `givenFreshClock_whenSettingAPastInstant_thenItContinuesFromThere` (2020-01-01, then 5 s of base time later 2020-01-01T00:00:05); `givenSetClock_whenSettingAnEarlierInstant_thenItIsRefusedAndUnchanged`; IT: the route sets the clock the pick services use (`Clock` bean by type), a foreign address gets 403, `dev` alone gets 404 and has no `SimulationClock` bean.
- [ ] Run red, implement (an `AtomicReference<Duration>` offset over an injected base clock), run green: `./scripts/test-feedback.py integration 'Simulation*IT' --unit 'Simulation*Test'`.
- [ ] Commit `feat(sim): let the simulation set its clock`.

### Task 2: Stand-in with its own guild, time and chat

**Files:** Modify `state.py`, `server.py`, `compose.yaml`, `ctc-sim.sh`; Create `guild-guides.json`; Test `sim/tests/test_discord_standin.py`.

**Interfaces, produces:**
- Environment `CTC_SIM_GUILD` (default `guild.json`, only a plain file name beside `state.py`) for compose and `ctc-sim.sh`.
- `State.now() -> datetime`; every message has `timestamp` (ISO, UTC).
- `POST /sim/clock {"instant"}` at the stand-in: forwards to CTC first, then moves its own time; CTC's refusal is passed on and changes nothing.
- `POST /sim/view/message {"as", "channelId", "content"}` → 200 message, 403 without view right.
- `GET /sim/view/state` additionally: `now`, `members` (`id`, `username`, `bot`, `color`), `guild.icon`.

- [ ] Tests, one per line above, plus: default guild unchanged; a guild name with `/` or `..` stops the start.
- [ ] Guild file: server "Community Team Cup"; roles per team; channels `#announcements`, `#match-day-info`, `#results`, `#leaderboards`, category "Match Days", category "Teams" with the private channels of both filmed teams, private `#stewards`; members: admin, two stewards, per filmed team a manager and three drivers.
- [ ] Run `python3 -B -m unittest discover -s sim/tests`, commit `feat(sim): give the Discord stand-in its own guild, time and chat messages`.

### Task 3: The Discord-like page

**Files:** Create `view/guide.html`, `guide.css`, `guide.js`, the lightning logo as `view/bolt.svg`; Modify `server.py` (`GET /guide`, static names); Test `sim/tests/test_guide_view.py` (needs Playwright, skips without).

**Interfaces, produces:** `/guide?as=<member>&channel=<id>` with the test IDs of `/view` where the element exists there, plus `command-option-<name>`, `select-<custom_id>`, `option-<value>`, `modal`, `modal-submit`, `member-name`. `window.guideReady` is true after the first render; `window.guideRender()` re-renders at once.

- [ ] Tests: typing `/` lists the registered commands with description and bot name, Enter sends one; a select opens its list, a multi-select keeps choices until it closes and then sends them once; a modal submits text and select values like `/view`; `**bold**`, `<@id>`, `<t:…:F>`, `<t:…:R>` render as Discord does, relative to `now`; bot messages carry "APP", private ones "Only you can see this"; HTML in a message stays text.
- [ ] Implement, look at screenshots of every state beside the real client, run the tests, commit `feat(sim): add a Discord-like page for the guides`.

### Task 4: The season

**Files:** Create `season.py`, `admin.py`; Test `sim/tests/test_guide_season.py`.

**Interfaces, produces:** `season.SEASON` (dataclass: teams, drivers, pool, excluded tracks, matchdays, filmed match, setup); `season.problems(real_names: set[str]) -> list[str]`; `admin.Admin(page, base_url, standin_url)` with `restore(seed)`, `apply_environment()`, `build(SEASON) -> Built` (IDs of season, match, race, matchday, channels), `open_picks(deadline)`, `save_setup(setup)`, `post_settings()`, `approve_pick()`, `post_lineups()`, `apply_lineup(team)`, `open_reporting(deadline)`, `publish_ruling(case, text)`.

Data: the eleven categories with the filters and the ten One-Makes of the design's season; the 46 left-out layouts by catalog name; matchdays 19–21 Mar, 16–18 Apr, 14–16 May, 18–20 Jun, 20–22 Aug, 17–19 Sep, 22–24 Oct, 19–21 Nov 2027; lineup size 6; distance in laps; profile `CTC_2027`.

- [ ] Tests: eleven categories, ten One-Makes, eight matchdays; eight drivers in both filmed teams and six in the others; PSN IDs are 3 to 16 characters and unique; the setup obeys Rulebook 2.2, 3.2 and 3.3; `problems` finds a name of the list `~/.ctc-sim/guides/real-names.txt`, ignoring case and spaces.
- [ ] `build` stops with the entry's label when a pool entry matches no car, and with "Apply the track environment data" when the filmed track has no verified time of day.
- [ ] Build it once on the real instance, check season page, match channel and `/lineup` by hand, commit `feat(sim): build the guide season through the admin pages`.

### Task 5: Recorder

**Files:** Create `script.py`, `recorder.py`; Test `sim/tests/test_guide_recorder.py`.

**Interfaces, produces:** `Guide(name, title, facts, chapters, prepare, closing)`; `Chapter(title, steps)`; steps `Command(who, channel, text)`, `Click(who, label)`, `Choose(who, options)`, `Fill(who, field, text)`, `Submit(who)`, `Say(who, channel, text)`, `Show(who, channel)`, `Offstage(call)`, `SetTime(instant)`, each with `caption: str | None`, `expect: str | None`, `hold: float | None`. `record(guide, stage, out) -> pathlib.Path` writes `take.json` and `shots/NNNN.png` at device scale 2. `StepFailed(step, reason, screenshot)`.

- [ ] Tests with a fake stage: every visible change gives exactly one shot; a click stores the element's box and the cursor before it; typed text gives one shot per word; a missing `expect` raises `StepFailed` with the step and leaves no `take.json`; `SetTime` during an open dialog is refused.
- [ ] Commit `feat(sim): record a guide as stills with cursor positions`.

### Task 6: Renderer

**Files:** Create `timeline.py`, `render.py`, `stage.html`; Test `sim/tests/test_guide_timeline.py`.

**Interfaces, produces:** `timeline.build(take) -> Timeline` (shots with start, end, zoom box, cursor path, caption); `Timeline.chapters_text()` (YouTube format, first line `0:00`), `Timeline.srt()`; `render.render(take_dir)` writes `<name>.mp4`, `chapters.txt`, `<name>.srt`, `youtube.txt`, `thumbnail.png`, `contact-sheet.png`.

Timing: a caption stays `max(2.5, 0.38 × words + 0.8)` seconds, a click 0.6 s, a zoom 0.5 s eased, title card 3 s, facts card 7 s, closing card 6 s. Zoom never magnifies a still beyond its own pixels.

- [ ] Tests: caption durations for 3 and 20 words; no gap and no overlap between shots; chapters at least 10 s long, as YouTube requires, at least three; SRT numbering and times; a zoom box outside the picture is moved inside.
- [ ] Render only frames that differ and repeat the others; write to a temporary folder and move it at the end.
- [ ] Commit `feat(sim): render a guide video from its stills`.

### Task 7: `/lineup` and the command

**Files:** Create `lineup.py`, `guide.sh`, `requirements.txt`; Modify `sim/README.md`, `README.md`, `.claude/rules/discord.md`; Test `sim/tests/test_guide_scripts.py`.

**Interfaces, produces:** `guide.sh record <name>|all`, `guide.sh render <name>|all`, `guide.sh setup` (environment only); `GUIDES: dict[str, Guide]`.

- [ ] Script as in the design: open, five drivers, **New driver**, **Review lineup**, **Confirm lineup**, **Replace lineup** with one swap, **Confirm with 5 of 6 drivers** shown without a click.
- [ ] Tests: `test_given_any_single_guide_then_its_preparation_starts_from_the_season`; every caption has at most 20 words and no dash as separator; button labels used in a script exist in the Java handlers; `guide.sh` stops `ctc-sim` after a failure and refuses to start beside a running one.
- [ ] Record on the Mac while watching it, check the contact sheet and the video, show it to the owner. The look of all three depends on this approval.
- [ ] Commit `feat(sim): add the video guide for /lineup`.

### Task 8: `/picks`

- [ ] Needs the pick lock of pull request #678. Script as in the design, with the opponent's view and the locked state after the approval. Record, check, show, commit `feat(sim): add the video guide for /picks`.

### Task 9: `/incidents`

- [ ] Preparation: applied lineups, reporting opened with the deadline Sunday 21 March 2027, 19:00 UK (20:00 Berlin). Script as in the design with two chat answers in the thread and the ruling "forcing another driver off the track", 10 seconds. Record, check, show, commit `feat(sim): add the video guide for /incidents`.
- [ ] Wiki: a section on `Matchday-Simulation` for the maintainer; links to the videos on `Discord-Integration` and `Incident-Reporting` once the owner has uploaded them.
