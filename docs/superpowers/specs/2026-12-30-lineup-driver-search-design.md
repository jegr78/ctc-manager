# Driver search in /lineup

## Intent

Season 2027 starts without registered drivers. Teams do not submit a roster and may add drivers during the season, so
rosters grow out of the submitted lineups. Managers must find existing drivers without typos and duplicates, and the
owner must not have to correct assignments afterwards.

## Goals

- A manager finds any existing driver from the `/lineup` dialog by PSN ID, nickname or earlier PSN ID.
- A driver a team submitted once this season is offered to it again.
- A driver who already raced for another organisation this season can never be stored for a second one, except as a guest.
- A registration moves to another organisation only through an explicit choice by management.

## Non-goals

- No roster takeover from the previous season and no roster submission.
- No guest starts in the dialog, and no new automatic guest rows. Outside the result import, guests stay an explicit action in the admin area.
- No new recording of the `/lineup` video. Its button, field labels and flow stay valid.

## Approaches

1. **Search behind "New driver" (chosen by the owner).** The modal stays, the bot searches after it is submitted. Matches
   appear only after submitting, but the flow and the video stay valid.
2. **Autocomplete options on the command.** Suggestions while typing, as in `/stats`. Drivers would be entered before the
   race is known, the command needs a new registration and the flow differs from the video. Discord offers no
   autocomplete inside modals.

## Behaviour

### Search

- "New driver" opens the unchanged modal. The search covers all drivers, including inactive ones.
- An exact match on PSN ID or alias, ignoring case, is selected at once and named in the note.
- Otherwise drivers whose PSN ID, nickname or alias contains the text or is similar to it appear in a selection of at
  most 25, best match first. Each row shows PSN ID and the last team with its season, taken from results only. The search
  never reveals another team's unpublished lineup.
- Below the selection, "Add <PSN ID> as a new driver" keeps the entry as a proposal, and a back button returns to the
  driver list. Text that is no valid PSN ID can search but cannot be added.
- Names are also compared without their team tags, because drivers rename themselves when they change teams.
- Without any match the entry becomes a proposal immediately, as today.

### Remembered drivers

- The driver list contains the organisation's registered drivers plus every driver in the latest revision of its
  lineups this season, applied or not. This includes proposals that have no driver record yet.
- "Use this lineup for the next race" carries searched drivers and proposals too.

### One organisation per season

- Once a driver has a non-guest result for an organisation in a season, he can only be stored for that organisation in
  that season. Nobody can override this, management included. The only other option is a guest start, entered explicitly
  in the admin area.
- Sub-teams of one community are the same organisation, and a replaced team and its successor count as one. The existing
  rule of one team per matchday still applies to sub-teams. A guest result does not bind a driver.
- One shared rule guards every path that writes a registration, a lineup row, a result or a lineup submission: the
  dialog, management corrections, applying, the race lineup editor, the results editor, the driver page, the driver sheet
  import, result imports, driver merges, parent team changes and team replacements. A refusal names the other team. In
  the admin area it also points to the guest start.
- A result marked DNS does not bind a driver, because he did not start.
- A write is refused only when it adds a second organisation. Unrelated edits of a season that already breaks the rule
  stay possible.
- No new path turns a driver into a guest by itself. The result import keeps its behaviour: it stores a start for another
  organisation than the registered one as a guest start.
- The owner runs no imports anymore, so they get no new controls. They only never store a non-guest start or a
  registration that breaks the rule.
- Records from earlier seasons that break the rule stay readable and restorable. The data audit reports them.

### Moving a registration

- A driver registered for another organisation without a non-guest result there may move, but only through an explicit
  choice in the admin area. The teams and the driver agree on it outside the app first.
- A team may submit such a driver. Only the admin page warns, because the registration comes from another team's
  lineup and that lineup may still be unpublished.
- The move is refused while the driver is in a race lineup of the old organisation for a race without results. Management
  takes him out there first. Otherwise he could score for both.
- The apply form shows one unchecked checkbox per such driver, naming the driver and both teams. Without it the lineup
  is not applied and nothing is stored. The server checks the choice against the current registration, so a stale form
  never moves anyone.
- The driver page asks for the same explicit choice. The driver sheet import keeps its preview with the
  Skip choice. It reports a driver who may not move instead of moving him.

### Registration on apply

- Applying a lineup registers every driver in it who has no registration this season, including linked ones, for the
  organisation's main team, because drivers are managed there. Today a newly created driver is registered for the
  fielding sub-team. The race lineup row keeps naming the sub-team.

## Constraints

- No schema change: the lineup payload keeps its shape.
- Submission checks run inside the existing write transaction, so a result saved meanwhile is seen.
- `sim/guides/lineup.py` must run unchanged. Its new driver must have no similar name in the guide season.

## Tests

- Unit: ranking and limits of the search, dialog steps, carry-over to the next race.
- Integration: refusal on every write path, guest exception, apply with and without the move choice, a stale move choice,
  registration on apply, proposals remembered, the audit check in `DataAuditServiceIT`.
- `sim/tests/test_guide_scripts.py` stays green without edits. A handler test replays the steps of the `/lineup` guide.
- A driver in an applied lineup of one team is moved, then scores for both teams: refused before the move.
- A season that already breaks the rule accepts unrelated edits.

## Documentation

`.claude/rules/discord.md`, `.claude/rules/scoring.md`, `README.md` and the wiki page of `/lineup`.

## Builder's calls

- Class layout and exact texts. The similarity threshold is the 0.8 of `DriverMatchingService`.
