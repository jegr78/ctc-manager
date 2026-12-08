# racecast league graphics: racecast side, implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** racecast installs the league service's graphics in the Sheet slots their names match, swaps the race-scoped ones when the Director switches the leg, and never sends a result over a leg that already has one without asking.

**Architecture:** A new pure module `src/scripts/league_graphics.py` resolves a CTC name to a Sheet slot through the asset aliases, installs graphics atomically, and keeps one mark per slot in `graphics/.league-graphics.json`. The Control Center's event load and the relay's `POST /league/race` both call it with the event's graphic list saved in `league-graphics.json` beside `league-event.json`. The result exporter stops moving the current race on its own and holds a finish on a leg that already has a sent result until the Director decides.

**Tech Stack:** Python 3.12 stdlib, the relay (`src/relay/racecast-feeds.py`), Director Panel HTML/JS, stdlib test scripts under `tests/`.

**Spec:** ctc-manager `docs/superpowers/specs/2026-12-08-racecast-league-graphics-design.md`. This plan moves into the racecast branch that implements it.

## Global Constraints

- The CTC names, exactly: `Overlay`, `Lineups`, `Race Info`, `Lobby Settings`, `Matchups`, `Schedule`, `Power Rankings`, `Standings`, `Race Results`. Matching ignores case and surrounding spaces.
- A name goes to the row whose alias equals it; without such a row, to the OBS-referenced graphic whose file stem equals it; otherwise it is reported and not installed. `Overlay` always installs to `Overlay.png`.
- No new OBS source and no change to the OBS collections.
- Only an exact name match replaces a Sheet graphic. A slot CTC does not fill keeps its Sheet graphic.
- Every fetch goes through `league_result.fetch_graphic` (same origin, key, 4 MB, PNG check).
- The leg changes only by the Director (`POST /league/race`) or the Control Center before the stream; the relay never advances it.
- The contract only grows; `overlay_url` keeps working for a service without `graphics`.
- Tests: stdlib scripts (`python3.12 tests/<file>.py`), each guard falsified once and restored from a `git stash create` snapshot; lint with `~/.venvs/racecast-e2e/bin/python tools/lint.py`.

## Review Focus

1. A Sheet alias "lineups " with a trailing space and other case matches `Lineups`; test in Task 2.
2. Two rows aliased to the same CTC name: the first in Sheet order wins and the load warns about the second; test in Task 2.
3. A leg switch while OBS is unreachable still installs the files and answers `obs: false` with the note, never a 500; test in Task 5.
4. The relay restarting between a finished race and the Director's decision keeps the held state from the event file, so it does not send on restart; test in Task 6.
5. A Sheet download while another event's marks remain overwrites those slots and drops their marks; test in Task 4.

---

### Task 1: Parse the event's graphics

**Files:**
- Modify: `src/scripts/league_service.py` (`fetch_event`, new `event_graphics`)
- Test: `tests/test_league_service.py`

**Interfaces:**
- Produces: `GRAPHIC_NAMES` (tuple, the nine names in the order above), `event_graphics(doc, service_url) -> dict[str, dict[str, str]]` ({race: {canonical name: url}}); `fetch_event` returns `dict(event, graphics=...)`. `event_overlays` stays and is folded in: a race without a `graphics` list but with `overlay_url` gets `{"Overlay": url}`.

Keep only names in `GRAPHIC_NAMES` (case-insensitive, stored in canonical spelling), same-origin URLs, contract race ids, the first entry per name.

- [ ] **Step 1: Failing tests:** `t_event_graphics_keeps_known_names_on_the_service`, asserting a foreign host, an unknown name (`Bracket`) and a duplicate are dropped and `lineups` becomes `Lineups`; `t_event_graphics_reads_a_legacy_overlay_url`.
- [ ] **Step 2:** `python3.12 tests/test_league_service.py`; expected: AttributeError.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Expected: ALL PASS.
- [ ] **Step 5:** Commit `feat(league): read every graphic a league event names`.

### Task 2: Slots and installation

**Files:**
- Create: `src/scripts/league_graphics.py`
- Modify: `src/racecast.py` (remove `_league_overlay_mark` and `_league_overlay`, `LEAGUE_OVERLAY_MARK`)
- Test: `tests/test_league_graphics.py` (new), `tests/test_league_event_cli.py`

**Interfaces:**
- Produces:
  - `MARK = ".league-graphics.json"`
  - `slot_for(name, graphics_dir, expected) -> str | None`: `expected` is the OBS-referenced stems (`placeholders.expected_graphics_from_template`), aliases come from `asset_metadata.read(graphics_dir)`.
  - `install(cfg, ref, race, graphics, graphics_dir, expected, fetch=league_result.fetch_graphic, reload_obs=None) -> dict` with `installed` ({name: slot}) and `warnings` (list of str). It writes each PNG through a `.tmp` staging file and `atomic_replace.replace`, calls `reload_obs(slot, path)` (returns `(ok, note)`), and records `{slot: {"ref", "race", "name"}}` in `MARK`.
  - `marks(graphics_dir) -> dict`, `stale_slots(graphics_dir, ref) -> list[str]` (slots marked for another ref).
  - The old `.league-overlay.json` is read once as a mark for `Overlay` and removed.

Warnings, exact wording: `"{name}: no Sheet row is named or aliased so"`, `"{name}: {slot} is aliased twice, the first row is used"`, `"{name}: not loaded, {error}"`, `"{slot} still shows the {name} of {ref}"`.

- [ ] **Step 1: Failing tests** (temp graphics dir, fake fetch writing a PNG, fake reload):
  - `t_alias_matches_ignoring_case_and_spaces` (alias `" lineups "` on `Starting Grid` → `Starting Grid`).
  - `t_a_stem_matches_without_alias` (`Schedule` → `Schedule`).
  - `t_an_unmatched_name_is_reported_and_not_installed` (`Matchups` with no row).
  - `t_overlay_always_installs_to_overlay_png`.
  - `t_a_second_alias_for_one_name_warns`.
  - `t_a_refused_fetch_keeps_the_previous_graphic_and_its_mark`.
  - `t_the_old_overlay_mark_becomes_a_slot_mark`.
  - In `test_league_event_cli.py`, port the overlay cases to the new module.
- [ ] **Step 2:** Run both files; expected: ImportError.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Expected: ALL PASS.
- [ ] **Step 5:** Commit `feat(league): install league graphics in the Sheet slots their names match`.

### Task 3: Event load

**Files:**
- Modify: `src/racecast.py` (`league_event_load_data`, CLI print), `src/ui/control-center.html` (load result)
- Test: `tests/test_league_event_cli.py`

**Interfaces:**
- Consumes: Tasks 1 and 2.
- Produces: `league_service.graphics_path_in(runtime_dir)` → `league-graphics.json` holding `{"ref", "races": {race: {name: url}}}`, written on every load; the load result gains `installed` ({name: slot}) and `warnings` (list), replacing `overlay` and `warning` (the CLI prints each warning; the Control Center lists them under the load).

Install the graphics of `doc["current"]`, then add a warning for each `stale_slots` entry of another ref.

- [ ] **Step 1: Failing tests:** load an event with `Lineups` and `Matchups` for leg 1, assert `installed == {"Lineups": "Starting Grid", "Matchups": "Weekend Info"}` with aliases set, `league-graphics.json` holds both legs; loading another event without graphics warns `"Starting Grid still shows the Lineups of REF"`.
- [ ] **Step 2–4:** Run, implement, ALL PASS; update the event-sim `party.act_league` (`out.update(...)` keys) and `ctc/matchday.toml` expectation (`result('league').installed['Overlay'] == 'Overlay'`).
- [ ] **Step 5:** Commit `feat(league): an event load installs the current leg's league graphics`.

### Task 4: The Sheet download respects CTC slots

**Files:**
- Modify: `src/relay/get-graphics.py` (replace `forget_league_overlay`)
- Test: `tests/test_graphics.py`

**Interfaces:**
- Produces: `league_owned(out_dir, event_ref) -> set[str]` (slot file names marked for the loaded event); the download skips those names and the reset leaves them alone; marks of another ref are dropped when the download writes or resets their slot.

`event_ref` comes from `league_service.read(league_service.path_in(runtime_dir))`; no event loaded means nothing is owned.

- [ ] **Step 1: Failing tests:** `t_a_download_leaves_a_slot_ctc_fills_for_the_loaded_event`, `t_a_download_takes_back_a_slot_of_another_event` (mark dropped, file replaced).
- [ ] **Step 2–4:** Run, implement, ALL PASS.
- [ ] **Step 5:** Commit `fix(graphics): a Sheet download keeps the slots the loaded league event fills`.

### Task 5: The Director switches the leg

**Files:**
- Modify: `src/relay/racecast-feeds.py` (`_league_post` `race` branch, `graphic/take` branch), `src/scripts/league_result.py` (`install_graphic` target), `src/director/director-panel.html` (show installed graphics and warnings after a switch)
- Test: `tests/test_league_routes.py`, `tests/test_league_result.py`

**Interfaces:**
- Consumes: Task 2, `league-graphics.json` from Task 3.
- Produces: `POST /league/race` answers `{"ok", "current", "installed", "warnings", "obs"}` after installing the chosen race's graphics; `league_result.install_graphic(staged, graphics_dir, slot)` and the take resolve `slot_for("Race Results", …)`, answering 409 `{"error": "no Sheet row is named or aliased Race Results"}` without one.

- [ ] **Step 1: Failing tests:** switching to leg 2 installs leg 2's `Lineups` file and calls OBS once per slot; OBS unavailable → `obs: false`, files installed, 200; the take writes `Weekend Info.png` when that row is aliased `Race Results`; no such row → 409.
- [ ] **Step 2–4:** Run, implement, ALL PASS.
- [ ] **Step 5:** Commit `feat(league): the Director's leg switch puts that leg's graphics on air`.

### Task 6: No automatic advance, a held finish

**Files:**
- Modify: `src/scripts/league_result.py` (`Exporter.observe`, `_advance` removed, `_finished`, new `assign_finished`, `status`), `src/scripts/league_service.py` (event field `held`), `src/relay/racecast-feeds.py` (`POST /league/result/assign`), `src/director/director-panel.html`
- Test: `tests/test_league_result.py`, `tests/test_league_routes.py`

**Interfaces:**
- Produces:
  - `observe` never changes `current`.
  - `_finished`: when `status_of(results_path, ref, current)` already has a sent result, store the result in the recording, set `held=True` on the event and queue nothing.
  - `assign_finished(race) -> dict`: sets `current=race`, keeps `finished`/`finished_at`, rebuilds from the live finished race, queues it and clears `held`. `resend(None)` also clears `held` (send again for the same leg).
  - `status()["event"]["held"]`; the panel shows "Leg N already has a result" with two buttons: "Send again for leg N" (`/league/result/send`) and "Send as leg N+1" (`/league/result/assign`, hidden on the last leg).

- [ ] **Step 1: Failing tests:** a race starting to count after a finish leaves `current` alone; a second finish on leg 1 with a sent result queues nothing and sets `held`; `assign_finished("leg-2")` queues the live result for leg 2; a new Exporter on the same files reports `held` and does not send.
- [ ] **Step 2–4:** Run, implement, ALL PASS; update `tests/test_event_sim_*` and `ctc/matchday.toml` if a scenario relied on the advance (the CTC matchday has one leg per race step, check `league` and `move_back` steps).
- [ ] **Step 5:** Commit `fix(league): only the Director moves the current leg, and a second finish waits for a decision`.

### Task 7: Control Center source marker

**Files:**
- Modify: `src/racecast.py` (`assets_files_data` adds `"source": "ctc"` for marked slots of the loaded event), `src/ui/control-center.html`
- Test: `tests/test_league_event_cli.py` or the existing assets data test

- [ ] **Step 1:** Failing test: a marked slot lists `source: "ctc"`, others none.
- [ ] **Step 2–4:** Run, implement (a "CTC" badge beside the graphic name), ALL PASS.
- [ ] **Step 5:** Commit `feat(control-center): show which graphics come from the league`.

### Task 8: Contract, docs and the matchday simulation

**Files:** `src/docs/design/league-service.openapi.yaml`, `src/docs/design/league-service.md`, `src/relay/CLAUDE.md`, `tools/CLAUDE.md`, `src/docs/wiki/Director.md`, `tools/event-sim/ctc/matchday.toml`, `tools/event-sim/roles/ctc_admin.py`

- [ ] **Step 1:** Contract: `graphics` items `{name, url}` with the name list, `GET /v1/graphics/{race}/{slug}.png`; docs for aliases, the leg switch and the held finish.
- [ ] **Step 2:** Simulation: the admin posts pairings, schedule and power rankings before the stream; the simulated Sheet aliases `Starting Grid` as `Lineups`; the `league` step expects `installed` to hold `Lineups` and `Matchups`; a still at `on_air` shows them. Run the scenario check (`--check`) and the full film once.
- [ ] **Step 3:** Commit `docs(league): league graphics, the leg switch and the held finish`.
