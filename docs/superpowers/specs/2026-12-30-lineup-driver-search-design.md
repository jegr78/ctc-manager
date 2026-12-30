# Driver search in /lineup

## Intent

Season 2027 starts without registered drivers. Teams do not submit a roster and may add drivers during the season, so
rosters grow out of the submitted lineups. Managers must find existing drivers without typos and duplicates, and the
owner must not have to correct assignments afterwards.

## Goals

- A manager finds any existing driver from the `/lineup` dialog by PSN ID, nickname or earlier PSN ID.
- A driver a team submitted once this season is offered to it again.
- A driver who already raced for another team this season is refused.

## Non-goals

- No roster takeover from the previous season and no roster submission.
- No guest starts in the dialog, and no automatic guest rows anywhere. Guests stay an explicit action in the admin area.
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
- Without any match the entry becomes a proposal immediately, as today.

### Remembered drivers

- The driver list contains the organisation's registered drivers plus every driver in the latest revision of its
  lineups this season, applied or not. This includes proposals that have no driver record yet.
- "Use this lineup for the next race" carries searched drivers and proposals too.

### Drivers of other teams

- A driver is refused when he has a non-guest result for another organisation this season and is not registered for the
  fielding organisation. The message names the other team. Sub-teams of one community are the same organisation, and a
  replaced team and its successor count as one. The existing rule of one team per matchday still applies to sub-teams.
- Moving the driver on the admin driver page registers him for the new team and thereby lifts the refusal.
- A guest result does not block a driver.
- The rule runs in the search, on confirmation and when management corrects or applies a lineup. The message in the
  admin area points to the guest action of the race lineup.
- A driver only registered or submitted elsewhere may be fielded. The existing warning stays.

### Registration on apply

- Applying a lineup registers every driver in it who has no registration this season, including linked ones, for the
  fielding team, as it does today for newly created drivers.
- A driver registered for another organisation without a non-guest result there moves through `DriverTransferService`.
  The apply message names every move.

## Constraints

- No schema change: the lineup payload keeps its shape.
- Submission checks run inside the existing write transaction, so a result saved meanwhile is seen.
- `sim/guides/lineup.py` must run unchanged. Its new driver must have no similar name in the guide season.

## Tests

- Unit: ranking and limits of the search, dialog steps, carry-over to the next race.
- Integration: refusal, guest exception, admin move, registration and transfer on apply, proposals remembered.
- `sim/tests/test_guide_scripts.py` stays green without edits.

## Documentation

`.claude/rules/discord.md`, `README.md` and the wiki page of `/lineup`.

## Builder's calls

- Class layout, exact texts and the similarity threshold, starting from the 0.8 of `DriverMatchingService`.
