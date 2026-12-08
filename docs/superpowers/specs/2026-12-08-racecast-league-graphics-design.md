# racecast league graphics from CTC

## Intent

A CTC broadcast needs the match's graphics in racecast: lineups, race info, matchups, power
rankings, standings, schedule, the HUD overlay and, after the race, the provisional results. Today
the producer uploads each one to Google Drive and links it in the racecast Configuration Sheet.
Every graphic except the provisional results is final before the lobby opens, and CTC renders all
of them already. racecast should take them from CTC directly once the league service is
connected, so nobody copies files by hand.

The Sheet keeps working on its own. A league without a league service, or a slot CTC does not
fill, still uses the Sheet's link.

## Goals

- CTC stores every pre-match graphic when the admin generates it, and the league service names
  and serves the ones a match has.
- racecast installs a CTC graphic in the Sheet row whose alias, or name when the row has no
  alias, equals the graphic's name. The Sheet stays the one place that decides which slot shows
  what.
- The provisional results reach the row named "Race Results" through the existing result flow.
- The Control Center shows for each slot whether its graphic came from CTC or from the Sheet.
- In a multi-leg stream the Director Panel switches the current leg; graphics and results follow it.

## Non-goals

- A bracket graphic. CTC has none; it is a separate piece of work.
- The final results graphic (`results.png`). The broadcast is over when it exists.
- Videos, music and internal assets (flags, standby, intermission). They stay in the Sheet.
- Rendering on request through the API. The league service serves stored files only.

## Anti-goals

- No second mapping in racecast. Aliases already let each league decide what a slot holds.
- No silent replacement of a manually linked slot by something else: only an exact name match
  replaces a link.
- No new rule that withholds race info. It is public before the match, otherwise teams could not
  practise; an existing file is served.

## Approaches

1. **Graphics under fixed names, matched against the Sheet's aliases (chosen).** CTC delivers a
   list of name and URL; racecast matches names to rows. The league decides the slot in its
   Sheet, CTC knows nothing about slots.
2. Fixed kinds plus a mapping in the racecast profile. Rejected by the owner: a second mapping
   duplicates what aliases do.
3. A new "League" column in the Sheet. Rejected for the same reason.
4. One ZIP per match. Rejected: it saves nothing and makes reloading one graphic harder.

## The names

The contract and the CTC docs list these names. A league enters them as aliases.

| Name | Scope | CTC source | Stored at |
|---|---|---|---|
| `Overlay` | race | `OverlayGraphicService` | `uploads/races/<race>/overlay.png` (exists) |
| `Lineups` | race | `LineupGraphicService` | `uploads/races/<race>/lineup.png` (exists) |
| `Race Info` | race | `SettingsGraphicService` | `uploads/races/<race>/settings.png` (exists) |
| `Lobby Settings` | race | `LobbySettingsGraphicService` | `uploads/races/<race>/lobby-settings.png` (exists) |
| `Matchups` | matchday or playoff round | `MatchdayPairingsGraphicService` (regular), `PlayoffRoundOverviewGraphicService` (playoff) | new |
| `Schedule` | matchday or playoff round | `MatchdayScheduleGraphicService`, `PlayoffRoundScheduleGraphicService` | new |
| `Power Rankings` | season | `PowerRankingsGraphicService` | new |
| `Standings` | season | `StandingsGraphicService`, final standings of the regular season | new; combined graphic for group phases is new |
| `Race Results` | race, after the race | `ProvisionalScoresGraphicService` via `graphic_url` | exists |

Matching is case-insensitive and ignores surrounding spaces.

## CTC

### Storing what is generated today on download

Matchups, schedule, power rankings and standings are rendered as bytes for a download or a
Discord post. Each generation also writes the file, replacing the previous one, with the existing
store-then-swap pattern (`FileStorageService`, delete the old file after commit):

- Matchups and schedule per matchday or playoff round. The matchday overview download renders the
  same content as the pairings and is not delivered separately.
- Power rankings per season: the image the admin generated last, in the editor or with the
  matchday Discord post. They span all phases, so every match of the season gets it, playoff and
  placement matches included. The editor's order stays transient; only the image is stored.
- Standings per season: the final standings of the regular season. A regular phase without
  groups uses today's graphic. A phase with groups needs a new combined graphic over all groups,
  ordered like the website's combined GROUPS view (`calculateStandings(phase, null)`), with a
  template that fits every team of the phase on one image. Every match of the season gets this
  one image.

Where the files live and how a matchday or round finds them is the builder's call, following the
`uploads/races/<id>/` layout. Backups do not carry these files, like other generated graphics,
and a restored system shows the graphics again once the admin regenerates them.

### League service

- `GET /racecast/v1/event` gives each race item `graphics`, a list of `{"name", "url"}` with
  absolute URLs, holding only the graphics whose file exists. `overlay_url` stays for existing
  clients; it equals the `Overlay` entry.
- `GET /racecast/v1/graphics/{race}/{name}.png` serves a file behind the existing key chain. The
  name is a path slug of the fixed names (for example `power-rankings`), never a file path. An
  unknown name or a missing file answers 404 as versioned JSON through `RacecastErrorResolver`.
- The existing `GET /racecast/v1/overlay/{race}.png` stays.

## racecast

### Event load and leg choice

`league_event_load_data` generalises the overlay handling for the event's first leg:

1. Read the Sheet's rows (names, aliases) from the profile's asset metadata.
2. For each delivered graphic, find the row whose alias, or name without an alias, equals it.
3. Fetch the PNG through `league_result.fetch_graphic` (same origin, key, size and PNG checks)
   and replace `graphics/<row name>.png` atomically, then let OBS read the source again.
4. A graphic that matches no row is reported, not installed. A row CTC does not fill keeps its
   Sheet graphic.

CTC names reach the screen through the existing OBS image sources: a league aliases an existing
row, as "Starting Grid" with the alias "Lineups". No OBS source is added. `Overlay` keeps its
fixed target `Overlay.png`, also when the Sheet has no Overlay row, so today's behaviour stays.
A Sheet download leaves a slot alone while CTC fills it for the loaded event; otherwise it would
replace the CTC graphic with the placeholder or a stale Drive file.

Race-scoped graphics (Overlay, Lineups, Race Info, Lobby Settings) differ per leg because the
home side swaps.

### The current leg

An event with several legs has one explicit current leg that drives both the graphics and result
sending:

- The Director Panel is the primary control. It shows the current leg and switches it at any
  time during the stream ("Leg 1 · Leg 2 · ..."). The Control Center offers the same choice for
  preparation before the stream; nobody works there during the broadcast.
- Switching installs the chosen leg's race-scoped graphics at once, through the same fetch and
  OBS reload as the event load.
- Results go to the current leg. The relay no longer moves `current` on its own when the next
  race starts counting, so a lobby restart stays on the leg it happens in.
- When a race finishes on a leg that already has a sent result, racecast does not send over it
  silently. The Director Panel asks whether to send it as a new result for that leg (after a
  restart) or to switch to the next leg first. A forgotten switch therefore never overwrites the
  result of the previous leg.

The load result names every installed graphic and every warning. The mark file introduced for
the overlay becomes one mark per slot, so loading another event warns about each slot still
showing the previous event's graphic, and a Sheet download ends the mark for the slots it
rewrites.

### Race Results

The result flow stays: `POST /v1/result`, then `graphic_url` once CTC has rendered the revision,
then the director's USE AS RACE RESULTS. The take copies the graphic over the row whose alias or
name is `Race Results` instead of a fixed file name. Without such a row the take is refused with
a clear message.

### Control Center

The graphics view marks each slot "CTC" or "Sheet" and lists the names CTC delivered that no row
took. That makes a misspelt alias visible at once.

## Contract

`src/docs/design/league-service.openapi.yaml` and `league-service.md` in racecast gain the
`graphics` list, the endpoint and the list of names. Fields are only added; `v` stays 1.

## Left to the builder

- The storage layout for matchday, round and group files and the entity or lookup that finds
  them.
- How `asset_metadata` exposes row names and aliases to the event load.
- The exact Control Center layout of the source marker.
- The matchday simulation: generating the new graphics in CTC, aliases in the simulated Sheet,
  and checks that Program shows them.
