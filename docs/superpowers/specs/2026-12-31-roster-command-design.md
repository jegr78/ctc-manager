# /roster: team managers maintain their drivers, management approves

Status: approved by the owner on 2026-12-31. The points marked "call" were mine and are approved with it.

## Intent

Since v1.128.0 a roster grows only out of applied lineups. That is not enough: a team cannot say before the first race who
drives for it, cannot let a driver go and cannot report a new PSN ID. Team managers get a Discord command for this in their
private team channel. Nothing takes effect until management approves it in CTC Manager.

## Goals

- A manager adds, removes, renames and brings back drivers at any time, for the active season.
- Management decides per driver, and handles harmless requests together.
- Both sides learn what happened: management about new requests, the team about decisions.
- `/lineup` stays the short-notice way, also for new drivers. Its published video stays valid.
- A fourth video guide shows `/roster`.

## Non-goals

- Guest starts, taking over rosters from an earlier season, a limit for the size of a roster.
- An automatic message to the team a driver leaves. The owner talks to both teams first.
- A new recording of `/lineup`, `/picks` or `/incidents`.

## Anti-goals

- A driver of two organisations in one season. `DriverOrganisationRule` holds here without exception.
- A move to another organisation that happens by accident, for example through a collective approval.
- Telling one team what another team planned but did not publish.

## Approaches

1. **Requests of their own with a decision per driver (chosen).** A table of roster requests, one row per driver and change.
   A disputed driver does not hold up the others, and rejections keep their reason.
2. **A roster document with revisions, like lineups.** One approval covers the whole list, so one disputed driver blocks it, and
   two managers overwrite each other.
3. **Direct changes with a later check by management.** Quick, but the owner wants to approve every change.

## The roster

There is one roster per organisation and season. It consists of the `SeasonDriver` rows of the main team and its sub-teams.
New registrations go to the main team. A replaced team stands for its successor.

`SeasonDriver` gets the flag `inRoster`, true by default. `Driver.active` is something else, is not per season and stays as it is.

| Situation | Removing the driver |
|---|---|
| No binding result this season | The registration is deleted. The driver is free for other teams. |
| At least one binding result | `inRoster` becomes false. The driver stays registered and bound to the organisation. |
| In a lineup for an unfinished race | Refused. The message names the matchday. |

- A binding result is what `DriverOrganisationRule.boundTeams` counts. A DNS and a guest start do not bind.
- "In a lineup" means a stored lineup row or the latest submitted lineup, applied or not, of any team of the organisation.
  Otherwise applying that lineup would register the removed driver again.
- Before a registration is deleted, `DriverTransferService.keepAttribution` stores the team of results without a lineup row.
- Bringing a driver back sets `inRoster` to true. Assigning the driver on the driver page does the same (call).

Who sees a driver with `inRoster` false:

| Place | Behaviour |
|---|---|
| Driver list of `/lineup` | Missing. "New driver" still finds the driver, and the lineup may be submitted. |
| Applying such a lineup | The driver is in the roster again, and the success message says so. |
| Public website, `/stats`, rankings, scoring | No change. |
| Admin race lineup, results editor, live page | Still offered, because results may need a correction (call). |
| Driver page, driver list and team page in the admin | Shown with the label "No longer active" (call). |

`/lineup` remembers drivers from submitted lineups. An applied lineup no longer contributes to that memory, because its drivers are
registered by then. Without this change a removed driver would come back into the list.

## /roster in Discord

### Access

- The channel is a private team channel bound for the active season, and the member has the role of the bound team, as for `/lineup`.
- The member also has the role "Team Manager". Management enters its ID once in the Discord configuration. Without it `/roster`
  answers that management has to set up the role.
- Without an active season, or without a binding for it, the bot says so. Only one season can be active.
- Role, binding and season are checked again when the manager sends changes or withdraws a request.
- `/roster` runs when picks are enabled, and has a register button of its own beside the others.

### Dialog

```
/roster
MRL · Season 2027
Active: RA_Nick88, MRL_Falk, MRL_Kolb
No longer active: MRL_Hawke
Waiting for approval: add TNR_Pike, rename MRL_Falk to MRL_Falk99
Rejected: add ABC_Sand (reason)

[Add driver] [Remove driver] [Change PSN ID] [Bring back driver] [Withdraw request]

Your changes, not sent yet:
+ add NGR_Vance (new driver)
- remove MRL_Kolb: has no results, leaves the roster
[Send 2 changes] [Discard]
```

- **Add driver** opens the form with PSN ID and optional display name and searches as `/lineup` does: a known current or earlier
  PSN ID selects the driver, similar names are offered first, and otherwise the entry is a new driver.
- **Remove driver** offers the drivers in the roster and says before sending which of the two effects it has.
- **Change PSN ID** offers all registered drivers, then a form for the new ID of 3 to 16 characters.
- **Bring back driver** appears only when somebody is no longer active. Choosing such a driver under "Add driver" becomes the same change (call).
- **Withdraw request** appears only with open requests. Every manager of the organisation can withdraw them.
- Nothing is stored before **Send**. One dialog holds up to 20 changes, an organisation up to 50 open requests (call).
- The view lists rejections of the last 14 days with their reason, so a team sees them even if a channel message failed (call).
- Selects page at 25 options. Texts are English, private to the manager, escaped and without mentions.

### Refused at once

- A driver who already raced for another organisation this season. The bot names that team, as `/lineup` does.
- Removing a driver who is in a lineup for an unfinished race.
- A new PSN ID that belongs to another driver, as current or earlier ID. Management has to check whether both are one person.
- A second open request of the same organisation for the same driver or PSN ID.

If a driver is registered for another organisation but has not raced for it, the request is accepted. The bot says only that
management checks the change of team. It does not name the team, because that can come from an unpublished lineup.

## Requests

One row per driver and change: season, team, kind (add, remove, rename, bring back), driver or proposed PSN ID and display name, new PSN
ID, sender, time, and later the decision with admin, time and reason. Status: open, approved, rejected, withdrawn, closed.

- All rows of one **Send** share a durable request ID, so a repeated click stores nothing twice. One failing change stores none of them.
- Requests belong to their season and stay there when another season becomes active.
- After a rejection the team may ask again.
- Merging two drivers moves their requests to the driver who stays. A season with open requests cannot be deleted; decided ones go
  with it, as with team signups (call).

## Decisions in CTC Manager

A new page "Roster requests" (`/admin/roster-requests`) has a season filter, opens with the active season and shows the number of open requests
in the menu. Open requests are grouped by team, and decided ones are listed below.

Each open request shows what an approval would do now:

| What the page says | Decision |
|---|---|
| Free driver, brought back driver, removal, free new PSN ID | Approve or reject, also together with others |
| New driver without a similar name | Approve or reject, also together with others |
| New driver with similar names | Choose "Create new driver" or an existing driver. Nothing is preselected. Alone only |
| Driver registered for another organisation | Tick the move, which names both teams. Alone only |
| Not allowed any more, with the reason | Reject only |
| Already done, for example registered through a lineup | Close |

- A rejection needs a reason of at most 300 characters. The team reads it.
- Every decision runs under the season lock and judges the request again. The form carries what the page showed. If that changed, for
  example a removal that now only makes the driver inactive, the request stays open and the message names it.
- In a collective approval each request stands alone. One that changed or fails does not stop the others.
- A move uses `DriverTransferService` with the confirmation for exactly the team the page showed.
- A rename makes the new ID the current one everywhere and keeps the old one as alias. PSN IDs chosen for past matches stay.
- Two teams may ask for the same driver. After the first approval the other request turns into a move or a refusal.

The admin can still assign a driver directly. New on the driver page: "Remove from season" for the active season and "Bring back", with the same
rules and no request. The page asks before a removal and names its effect.

The lineup review page shows a notice when the organisation's latest roster request to add this driver was rejected: date and reason.
The admin decides.

## Messages

- **To management:** one message per **Send** in the channel of the team signups, `#system-messages`: team, season, number of changes and
  of open requests, no names. The field in the configuration is renamed to say that it serves both.
- **To the team:** one message per decision, or per team for a collective one, in the team's private channel: each driver, the outcome and the
  reason of a rejection.
- Both are sent after the commit, in the background, once, only with outbound integrations on, never during a restore. A failure is
  logged by ID and changes no decision.

## Data

- Migrations from V76 on: `season_drivers.in_roster`, the table `roster_requests`, `discord_global_config.team_manager_role_id`.
- The backup carries all three with new schema versions. Older archives restore everybody in the roster, no requests and no role.
  A validator checks requests before the wipe, within the row budget.
- The data audit reports requests that contradict themselves and drivers who left the roster but stand in a lineup for an unfinished race.
- Logs name IDs, never PSN IDs or reasons.

## Website

Before a team's first result its season page already lists the registered drivers, so an approved roster appears with the next
publication. Afterwards it lists the drivers who raced, as today. No code changes.

## The video guide

`roster` becomes the fourth guide of `sim/guides`, recorded with the same tools, look and season as the others and stored under
`~/.ctc-sim/guides/roster/`. The rules of `2026-12-29-command-guide-videos-design.md` apply. Management stays off camera.

- **Title:** "How to manage your roster"
- **Card:** Who: team managers. Where: in your Private Team Channel. When: at any time during the season.
- **Time shown:** Monday, 1 March 2027, before the first race.

| Chapter | Content |
|---|---|
| Open the roster | `/roster` shows active drivers and open requests |
| Add a known driver | Type part of the name, choose the driver from the matches |
| Add a new driver | PSN ID exactly as in the game, no match, new driver |
| Change a PSN ID | Choose the driver, enter the new ID |
| Remove a driver | The bot says what happens. A caption explains that a driver with results stays bound to the team |
| Send the changes | Check the list, **Send**. Caption: nothing is sent before this click |
| Withdraw a request | Open `/roster` again and take one back |
| The decision | The bot's message in the team channel, one approval and one rejection with reason. `/roster` shows the new roster |

- Closing: "Management approves every change.", "Nothing is sent before you click Send.", "Short of drivers on race day? Use /lineup."
- The guides' server gets the role "Team Manager" for one member of Northgate Racing. racecast's `guild.json` stays unchanged.
- New invented names pass the check against `real-names.txt`.
- I record after all texts of the bot are final and check the contact sheet. The owner approves the video by eye and uploads it.
  Then the link goes into the wiki.

## Delivery

Three pull requests in this order, each usable on its own:

1. **Roster state:** removing, bringing back and renaming as services, the driver page, `/lineup`.
2. **Command and approval:** `/roster`, requests, decisions, messages, the notice on the lineup review page.
3. **Guide:** script, simulation, recording.

README, `.claude/rules` and the wiki follow with the part they describe. Deployment and wiki need the owner's word.
After the deployment the owner enters the role ID and clicks the register button.

## Checks

- Unit and integration tests per rule above, on H2 and MariaDB, including a request that changed between page and decision and two requests for one driver.
- The replay of the published `/lineup` guide stays green and unchanged.
- Browser check of the new pages on desktop and phone.

## Left to the builder

- Names of classes, exact wording outside the texts above, division into tasks.
