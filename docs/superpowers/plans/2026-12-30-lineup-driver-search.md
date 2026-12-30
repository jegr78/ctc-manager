# Driver Search in /lineup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Managers find existing drivers in `/lineup` and see every driver their team submitted before.

**Architecture:** `DriverSearchService` ranks all drivers for one text. The dialog keeps its "New driver" modal and shows similar drivers after it. `LineupTargetService.choices` adds the drivers of earlier submissions.

**Tech Stack:** Java 25, Spring Boot 4, JDA gateway, JUnit, Mockito.

**Spec:** `docs/superpowers/specs/2026-12-30-lineup-driver-search-design.md`, sections "Search" and "Remembered drivers".

## Global Constraints

- Depends on `2026-12-30-one-organisation-per-season.md` being merged.
- The button "New driver", the modal with its fields and every text the guide expects stay unchanged. The video is not recorded again.
- No guest starts in the dialog.
- The dialog never names a registration or an unpublished lineup of another organisation.
- At most 25 matches. Similarity threshold 0.8, as in `DriverMatchingService`.
- No change of the slash command, no new registration, no migration.

## Review Focus

- A PSN ID with `_` or `*`: shown as typed, not as formatting.
- An old PSN ID typed: the driver appears under his current one.
- A match who is already in the lineup: a note, not a second entry.
- The lineup is full when a match is chosen: the selection stays, the existing message explains it.
- A driver merged or deleted while the dialog is open: the confirmation is refused with a readable message.

---

### Task 1: Search all drivers

**Files:** Create `domain/service/DriverSearchService.java`. Test `DriverSearchServiceIT`.

**Interfaces:**
- Produces: `DriverSearchService.search(String text): Result`; `Result(Hit exact, List<Hit> similar)`, `exact` null without one; `Hit(UUID driverId, String psnId, String displayName, String label)`.

- [ ] Tests: exact by PSN ID and by alias, ignoring case, with an empty `similar`; text contained in PSN ID, nickname or alias; similarity 0.8 found and below not; order is prefix, contained, similar, then PSN ID; 30 matches give 25; inactive drivers are found; the label is `RA_Nick88 · last team MRL (2026)`, taken from the newest non-guest result, and `RA_Nick88` without one; a registration or lineup without result never appears in it. Run, expect failures.
- [ ] Implement with `DriverMatchingService.findExactDriver` and `calculateSimilarity`. Load the last teams in one query for the 25 hits. Run, expect pass, commit `feat(discord): search all drivers for a lineup`.

### Task 2: Remember submitted drivers

**Files:** Modify `LineupChoice`, `LineupTargetService`, `LineupSubmissionService`, `LineupSubmissionRepository`, `MatchdayLineupAdminService`. Test `LineupTargetServiceTest`, `LineupSubmissionIT`.

**Interfaces:**
- Produces: `LineupChoice(UUID driverId, String psnId, String displayName, String label)`, `driverId` null for a proposal; `LineupChoice.key(): String`, the driver ID or `new:` plus the PSN ID in lower case; `LineupChoice.entry(): LineupPayload.Entry`.

- [ ] Tests for `choices`: a driver of the latest revision of any team of the organisation appears without being applied; one only in an older revision does not; a proposal appears, and as the driver once a driver with that PSN ID or alias exists; nobody appears twice; a driver bound to another organisation is missing; the label of a remembered driver names the main team, so it does not tell which sister team submitted him.
- [ ] Tests for `submit`: an existing driver without registration is accepted; a proposal that equals a PSN ID or alias becomes that driver; a deleted driver is refused. The team's receipt and `LineupTargetService.load` carry no warning about foreign registrations, the admin page still does. Run, expect failures.
- [ ] Implement. `canonical` drops the registration check for teams, because `DriverOrganisationRule.require` decides. The correction form keeps listing drivers with an ID only, and always every driver of the current revision, also one of another organisation. Today it shows him as "No driver" and saving drops him silently. Test that a saved correction keeps him.
- [ ] Run, expect pass, commit `feat(discord): remember the drivers a team submitted`.

### Task 3: The dialog

**Files:** Modify `LineupInteractionHandler`, `LineupSessionStore`. Test `LineupInteractionHandlerTest`.

**Interfaces:**
- Consumes: Tasks 1 and 2, `DriverOrganisationRule.require` through a new `LineupTargetService.refusal(UUID raceId, UUID teamId, UUID driverId): Optional<String>`.
- Produces: `Session.selected: LinkedHashMap<String, LineupChoice>` keyed by `LineupChoice.key()`. It replaces `Session.proposed`, so a remembered proposal counts once.

- [ ] Tests, all through "New driver":
  - exact match: selected, note `<PSN ID> is already registered and was selected.`
  - similar matches: selection "Choose a driver", buttons `Add <typed PSN ID> as a new driver` and `Back to the drivers`
  - choosing a match selects him and adds him to the list
  - adding the typed name creates the proposal with its display name
  - text that is no valid PSN ID shows matches without the add button, and without matches the existing format error
  - no match: proposal at once with today's note
  - a bound driver: refused with the text of the rule, not selected
  - a full lineup and a driver already selected, as in Review Focus
- [ ] Tests for the rest: "Use this lineup for the next race" carries searched drivers and proposals; "Remove new drivers" removes proposals only; "Replace lineup" restores both kinds.
- [ ] Guide test: replay every step of `sim/guides/lineup.py` with its guide roster and assert each `expect` text. `NGR_Falk` must have no match in that roster. Run, expect failures.
- [ ] Implement. Search runs in the deferred part of the interaction, never while the modal opens. Run, expect pass, then `python3 -m unittest sim.tests.test_guide_scripts` or the command its CI job uses, unchanged and green.
- [ ] Commit `feat(discord): offer existing drivers behind New driver`.

### Task 4: Documentation

**Files:** Modify `.claude/rules/discord.md`, `README.md`, wiki page of `/lineup`.

- [ ] Rule file: search, remembered drivers, no foreign warnings in the dialog, unchanged guide texts. README and wiki: how a manager finds a driver.
- [ ] Commit `docs(discord): describe the driver search`. Review, open the draft pull request, wait for the complete CI.
