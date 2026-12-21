# Live scoring with provisional scores

CTC Manager keeps one live state per leg: the current race positions, qualifying positions and fastest lap of the leg's lineup drivers. Telemetry from racecast feeds it where drivers run a sender; an admin fills in the rest by hand, or everything when no telemetry runs. Three readers use that state: a public page that shows positions and provisional team scores, the racecast `live-score` widget, and the leg's results editor as a prefill after the race.

## Why

CTC matches are also streamed on channels other than CTC's own, without racecast. Today the owner watches as a viewer and types the provisional scores into the stream chat by hand. With this feature the owner enters positions in CTC Manager and shares one link; commentators and viewers read the scores themselves. On CTC's own racecast broadcasts, a driver without a telemetry sender no longer breaks the live score, because the admin places that driver by hand while every other driver keeps coming from telemetry. Positions entered once also serve as the starting point of the official result.

## Goals

- An admin page per leg to enter and save race positions, qualifying positions and fastest lap at any time during a leg. Saved state survives a restart.
- Telemetry and manual entry combine per driver: drivers with a sender take their positions from telemetry, drivers without one are entered by hand.
- A public, read-only live page per pairing, reachable from the internet through Tailscale Funnel, that refreshes itself and shows driver positions and team scores (leg and match total).
- The racecast `live-score` widget answers from the same state and marks values as provisional.
- racecast keeps the widget alive without telemetry.
- After the race, the results editor can prefill from the live state. Nothing reaches `RaceResult` before an admin saves there.

## Non-goals

- Penalties, DSQs or incident outcomes in the live score. They follow the confirmed result as today.
- Live state for walkovers, byes or pairings without legs.
- A history of live states beyond the current one.

## Anti-goals

- A live write that changes results, lineups, standings or aggregated match scores. `aggregateMatchScores` never runs on the live path.
- `/admin` or `/racecast` reachable from the internet through the Funnel.
- A second scoring implementation. Points always come from `ScoringService.provisionalLegTotals` and `legTotals`.
- A public page that shows more than the published site shows about the pairing. Drivers appear by PSN ID like on the site; no internal ids other than the share token.

## Constraints

- The prod container binds the app to loopback 9092 and requires authentication outside `/racecast/**`, `/livez` and `/readyz`. The public site is static on GitHub Pages and needs an approved publication, so it cannot carry a page that refreshes every few seconds.
- racecast's `league_widgets.Live.body()` returns `None` without a dashboard snapshot, so today racecast never calls `/v1/live` without telemetry, and a widget value expires `HOLD_S` (30 s) after the last answer. racecast owns the contract (`gt-racing-broadcast/src/docs/design/league-service.openapi.yaml`); fields are only ever added.
- racecast's row `pos` is its own distance-based order, not the game's position. A roster entry without a sender appears as status `no_sender` at the end. The game's position per car is known to racecast as `gt7_position` (GT7 packet offset 0x84), currently used only for `_mismatches` and marked "online lobbies unverified" in `gt7_channels.py`.
- `provisionalLegTotals` needs per driver: race position, qualifying position, fastest lap flag.
- Flyway: a new migration (next free number, V55 at the time of writing).

## Approaches

Where the public page lives was the open choice:

- **A. Public read-only route in CTC Manager, exposed through Tailscale Funnel for that path only (chosen).** Immediate updates, no new external service, reuses the scoring in place. Costs an anonymous endpoint on the Box, which needs a share token and a request limit.
- **B. CTC pushes the state to an external store (for example Cloudflare KV) read by a static page.** Keeps the Box closed, but adds an external service, credentials and `OutboundPolicy` work.
- **C. Only a copyable chat line in the admin.** No hosting, but no link to share.

The owner chose A with Funnel. The Box already runs Tailscale; racecast reached CTC only inside the tailnet so far.

How telemetry and manual entry combine was settled in the conversation: telemetry delivers absolute game positions, so drivers without a sender fill the gaps. A first idea of switching a whole leg to manual when a sender fails was rejected by the owner as unnecessary.

## Design

### Live state per leg

A new table (V55) holds one row per race: source mode (`TELEMETRY` or `MANUAL`), a revision raised by every admin save, the last change time, and per lineup driver the manual race position, manual qualifying position, manual fastest-lap flag. It lives outside the backup entity packages, like `racecast_result_drafts`, because it is transient broadcast state. The latest telemetry rows per leg (driver, game position, status, fastest lap) stay in memory, like `RacecastQualifyingMemory` today; they are refreshed every two seconds while racecast sends.

The effective state of a leg is computed on read:

- **Mode `TELEMETRY`:** every lineup driver matched in telemetry with a game position takes that position. The remaining positions are gaps. Drivers without a sender fill the gaps in the order of their manually entered positions; while no collision exists each gets exactly the entered position. If telemetry now occupies an entered position (for example a car with a sender overtook), the drivers without a sender move into the current gaps in their entered order, and the admin page shows the shift as "P3 → P4". With exactly one driver without a sender and one gap, the driver takes the gap without any input. Only lineup drivers race in a CTC lobby (confirmed by the owner), so the number of gaps equals the number of drivers without a sender; a mismatch shows a warning on the admin page.
- **Mode `MANUAL`:** only manual values count. Used when no telemetry runs or when game positions are unusable. "Take over current order" copies the current effective state into the manual values.
- Qualifying positions follow the same rule from telemetry in qualifying mode (today's `RacecastQualifyingMemory` order), with manual entry for drivers without one. Once entered they are stored, so a restart no longer loses them.
- Fastest lap: exactly one driver per leg. A manual flag wins over telemetry `fastest`, so the admin can correct it; without a manual flag the telemetry driver holds it.
- Telemetry rows are keyed by the `race` field `/v1/live` already carries (the leg's race UUID). A row older than 30 s (racecast's `HOLD_S`) counts as stale: the driver keeps the last known position, marked "stale" on the admin page, until telemetry resumes or the admin enters a position. Rows with status `no_sender`, `dc`, `no_data`, `est` or `retired` join the drivers without a sender at once, because racecast sends only its estimated `pos` for them.

### Admin page

`/admin/races/{id}/live` lists the leg's lineup drivers sorted by effective position with team, source (telemetry, no sender, manual) and inputs for race position, qualifying position and fastest lap. It shows telemetry age, the provisional leg score and match total, the mode switch, "Take over current order", "Copy chat line" (for example `Provisional: ALF 45 : 39 BRV · Leg 2`) and the public link of the pairing. Saving goes through a form DTO and a service; the page refreshes its telemetry column by polling. Entry links from the race and match detail pages.

```
Leg 2 · ALF vs BRV      Telemetry 2 s ago    Mode: (•) Telemetry ( ) Manual
Pos  Driver         Team  Source       Quali  FL
 1   Test_Alpha_1   ALF   telemetry      2    ( )
 2   Test_Bravo_2   BRV   telemetry      1    (•)
 3   Test_Bravo_1   BRV   no sender [3]  [4]  ( )
 4   Test_Alpha_2   ALF   telemetry      3    ( )
 6   Test_Alpha_3   ALF   no sender [6]  [6]  ( )
Provisional: ALF 45 : 39 BRV · Total 88 : 80    [Save] [Copy chat line]
```

### Public live page

- `/live/{token}`: one unguessable token per pairing (match or playoff matchup), issued and revoked by an admin. It is stored as is, unlike racecast keys, because the admin page shows the link again and the token only grants read access to public data. The page shows the pairing title, every leg with its status, the current leg's driver positions with team colours, leg score and match total side by side, a "Provisional" label and the time of the last change.
- It polls a JSON endpoint under the same prefix every 5 s and works read-only without authentication. Server-rendered first view, small script for refresh.
- Security: a separate stateless chain for `/live/**`, ordered before the admin chain in `prod`/`docker`, permitting only GET, with a per-client request limit. Behind Funnel the client address comes from `X-Forwarded-For`, trusted only from loopback. Drivers show by PSN ID, as on the site.
- Host: Tailscale Funnel publishes only the `/live` path on port 443: `sudo tailscale funnel --bg --https=443 --set-path=/live http://127.0.0.1:9092/live`, giving viewers `https://<box>.ts.net/live/<token>`. Funnel allows only 443, 8443 and 10000 and always exposes the whole port: 10000 stays with the courtside TCD test, 8443 is kept free for a later Funnel use once Mailpit moves to a tailnet-only port, so 443 goes to CTC. Precondition, decided by the owner: courtside UAT and its `/console` move from 443 to a tailnet-only port, because every path on a Funnel port is public. CTC's private Serve route on 9443 stays without Funnel. This is an operator step on the Box, documented in `deploy/guides/host.md` and `operations.md`, which today forbid Funnel for CTC and the courtside 443 route, and change with this feature. `deploy/lib/host.py` guards only 9443, so the route does not disturb host setup.

### racecast widget

- `POST /v1/live` stores the telemetry rows in memory as input to the live state, then answers `live-score` from the effective state, with `provisional: true`.
- racecast changes (separate PR in `gt-racing-broadcast`): each row carries the game position as a new optional field; drivers in the roster without a sender are sent with status `no_sender`; with a loaded event and no snapshot, racecast still sends a minimal live state (empty `entries`) on its regular tick so the widget stays alive.
- The game position comes from each sender's own telemetry packet in offline and online lobbies alike (owner's decision); no separate online check precedes the work. The note "online lobbies unverified" in `gt7_channels.py` gets updated with the racecast change. Mode `MANUAL` stays the fallback should positions ever be unusable.

- Current leg on the public page: the leg with the most recent live change. Legs with saved results show their stored points labelled "Final"; the label "Provisional" applies only to legs scored from live state. Once every leg is saved the page shows the final match score. A token stays valid until an admin revokes it.

### Results editor prefill

`/admin/races/{id}/results?live=` prefills positions, qualifying positions and fastest lap from the effective live state, analogous to `?draft=`. Saving runs `RaceService.saveResults` and `aggregateMatchScores` as today. Saving the results deletes the leg's live state, so the public page and the widget switch to the stored points.

### Order of work

1. CTC Manager: live state, admin page, public page and JSON, token admin, widget answer from the live state, results prefill.
2. Box: Funnel path for `/live`.
3. racecast: game position field, `no_sender` rows, sending without telemetry.

Step 1 alone already replaces the chat messages: manual mode plus the public page work without telemetry and without racecast.

## Decisions made during implementation

- An entered position that is free holds. Only colliding entries move to the remaining gaps, in entered order.
- The single-gap auto-placement applies only when the leg has telemetry.
- Telemetry merges per driver. A post updates only the drivers it carries, an empty post changes nothing, and a `dc` or `no_sender` row removes the driver's position. Each driver goes stale 30 s after his last row.
- `retired` counts as without sender like `dc`, `no_sender`, `no_data` and `est`. racecast sets `game_pos` only for cars with a sender, so the `pos` of a retired car is an estimate, not a game position. A quiet status wins over a `game_pos` the row still carries.
- A `red_flag` row without `game_pos` places nobody: racecast relabels every unfinished car under red flag, quiet ones included. The driver keeps his last position and row time and goes stale like an omitted driver. A `red_flag` row with `game_pos` places him as usual, and an older racecast without `game_pos` freezes the order under red flag.
- Saving results forgets the leg's telemetry, and the feed stores no telemetry for a leg with results, so clearing the results later shows no positions from before the save. The qualifying order stays, because the racecast result review reads it for saved legs too.
- A leg that a CSV import linked to a Match and a PlayoffMatchup belongs to the playoff everywhere: the match page shows the playoff reference and its live link.
- Saving live positions answers 409 only for a stale revision or a leg with results; invalid positions answer 400 with the form.
- A stale telemetry row is editable. An entered position then wins over the stale one.
- Saving live positions for a leg that already has results is refused. The results editor owns that leg.
- Shared links use `ctc.live.public-base-url`, because the admin origin (Serve 9443) is not reachable through Funnel.

## Left to the builder

- Table and column names, JSON shape of the public endpoint, and the request limit value.
- Whether telemetry rows are matched once per call or cached per entry.
- Page layout details within the admin and public CSS rules.
