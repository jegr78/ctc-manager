# /roster Video Guide Implementation Plan (3 of 3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record "How to manage your roster" as the fourth guide.

**Architecture:** A guide script beside the three existing ones. The stand-in's guide server gets the manager role, `Admin` enters it, registers the command and decides requests off camera.

**Tech Stack:** Python, Playwright, ffmpeg, the `ctc-sim` Compose project

**Spec:** `docs/superpowers/specs/2026-12-31-roster-command-design.md`, section "The video guide". Starts after plan 2 is merged.

## Global Constraints

- `guild.json` and `/view` stay unchanged, because racecast uses them. No invented name equals one in `~/.ctc-sim/guides/real-names.txt`, and that file is never committed or quoted.
- Every bot text in the video comes from CTC Manager. A missing answer stops the run.
- A recording needs the `ctc-sim` project for itself. Never touch the bot lab or the box. Watch the run and clean up afterwards.
- The existing guides are not recorded again; their files under `~/.ctc-sim/guides` stay.

## Review Focus

- The new role must not change what the other three guides show (Task 1).
- Captions stay readable on a phone and correct when read without the picture (Task 3).

---

### Task 1: Prepare the simulation

**Files:** Modify `sim/discord_standin/guild-guides.json` (role "Team Manager", only for NGR Marlow), `sim/guides/admin.py` (`build_discord`: `teamManagerRoleId`, `register-roster-command`; new `create_driver(psn_id, name)`, `approve_requests()`, `reject_request(psn_id, reason)`); test `sim/tests/test_guide_season.py`, `test_discord_standin.py`

- [ ] Failing tests: exactly one member holds the role; `guild.json` has no such role; the new admin methods send the forms of the page. Implement, run `python3 -m unittest discover sim/tests`, commit `feat(sim): prepare the guide server for /roster`

### Task 2: Script

**Files:** Create `sim/guides/roster.py`; modify `command.py` (`GUIDES`), `guide.sh` (`GUIDES="picks lineup roster incidents"`), `sim/README.md`; test `test_guide_scripts.py`, and a replay of the steps in `RosterInteractionHandlerTest`

- [ ] Failing test: the script's labels exist in the bot's sources, as for the others. Write the eight chapters of the spec with `name="roster"`, `title="How to manage your roster"`, time `2027-03-01T19:00:00Z`, the card and closing lines of the spec. One request is approved, one rejected with a reason, off camera. Run, commit `feat(sim): script the /roster guide`

### Task 3: Record

- [ ] Check that no `ctc-sim` container runs, then `sim/guides/guide.sh record roster` in the background, watched.
- [ ] Look at `~/.ctc-sim/guides/roster/contact-sheet.png` and stills: every caption fits its picture, no text is cut, no real name.
- [ ] Give the owner the paths of video, thumbnail, title and description and wait for approval by eye. The owner uploads. Then add the link to the wiki and to the memory file of the guide links.
