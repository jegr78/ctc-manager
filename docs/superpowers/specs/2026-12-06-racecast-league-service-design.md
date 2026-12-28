# CTC Manager as racecast league service

racecast (GT Racing Broadcast) sends the live race state of a broadcast to a league's own service and shows the values the service computes as widgets in the stream and on the public live timing page. After the race it sends the final classification. CTC Manager becomes that service for CTC matches: it shows the live team-versus-team score of the current leg and turns the classification into a result draft that an admin reviews before anything is stored.

Work item: #482. Contract and racecast design: `league-service.openapi.yaml` and `league-service.md` in `jegr78/gt-racing-broadcast` under `src/docs/design/`. racecast owns the contract; fields are only ever added and receivers ignore unknown fields. CLR implements the same contract (CLR `docs/superpowers/specs/2026-11-29-racecast-league-service-design.md`).

## Goals

- racecast loads a CTC pairing by a reference shown on its match page and lists the pairing's legs as its races.
- During a leg the service answers every live call with both teams' live points, computed by the existing scoring.
- After a leg the service stores the classification as a draft. An admin reviews it in the leg's results editor and saves it there.

## Non-goals

- A second scoring implementation, penalties or disqualifications from racecast data. Penalties and DSQs stay a step after the confirmed result.
- Any call from the service to racecast.

## Anti-goals

- A wrong driver in the score or the draft because a fuzzy name match was taken silently.
- A result, lineup, driver or standing written before an admin confirmed it.
- A live call that writes anything or slows the relay down.

## Premises checked against the code

- **Qualifying.** The issue assumed qualifying data is stored before the race. It is not: `RaceResult.qualiPosition` exists only once results are saved, and the contract carries no grid. The service remembers the order of the last qualifying-mode live call per reference and race in memory and uses it for qualifying points. Without one the score has no qualifying points, and the draft review asks the admin for qualifying positions.
- **Import preview.** The issue named the existing import preview as the review step. The CSV/Sheets import works on whole pairings: an existing pairing needs `overwrite`, which replaces every leg, and protected legs require one scorecard per leg. racecast sends one leg at a time. The draft is therefore reviewed in the leg's own results editor (`/admin/races/{id}/results`), which saves exactly one existing race through `RaceService.saveResults` with its locks and guards.

## Design

### Access

- Paths: `/racecast/v1/events`, `/racecast/v1/event`, `/racecast/v1/live`, `/racecast/v1/result` (GET and POST), `/racecast/v1/graphic/{draft}/{revision}.png`.
- Keys: an admin issues a key per racecast profile on `/admin/racecast` and revokes it there. The key is 256 random bits as hex, shown once. Only its SHA-256 is stored, in `racecast_keys` (V51).
- `racecast_keys` and the later draft table live outside `org.ctc.domain.model` and `org.ctc.discord.model`, so backup archives leave them out and a restore leaves them untouched. The host recovery dump still contains them.
- In `prod` and `docker` a separate stateless security chain matches `/racecast/**` ahead of the admin chain. It accepts only `Authorization: Bearer <key>` of an unrevoked key, answers 401 with `{"v":1,"error":"unauthorized"}` otherwise, ignores CSRF for these paths and never accepts the admin's Basic credentials. A racecast key does not open `/admin`. `dev` and `local` stay open like the rest of the application.
- Every failure of the endpoints answers versioned JSON (`v`, `error`), never the admin error page.

### Reference and event

- A reference is `match-<uuid>` for a regular match or `playoff-<uuid>` for a playoff matchup. The match page and the playoff matchup page show it.
- `GET /v1/event?ref=` answers the title `<matchday or round> · <home> vs <away>` (at most 80 characters) and the legs in tie-break leg order (`TieBreakRule.LEG_ORDER`). Each race id is the leg's race UUID, its title `Leg N: <home> vs <away>` with the leg's own home team.
- `GET /v1/events` lists the pairings `GET /v1/event` answers whose first leg in leg order starts from 24 hours ago to 14 days ahead: `ref`, the same `title` and `starts_at` (the first leg's start as an ISO instant), sorted by start, at most 50. Pairings without a start time are left out. A leg linked to a playoff matchup lists as that playoff, even when a CSV import also linked it to a Match.
- An unknown or malformed reference, a bye, a walkover or a pairing without legs answers 404.

### Live score

- Widget `live-score`, form `score`, title "Live score": the two teams' short names and their points, without racecast's provisional marker. Both teams keep the pairing's order (match home and away, in playoffs the home team of race 1 first) in every leg.
- One leg: the labels are the short names. Several legs: the value switches every eight seconds between the current leg ("T-ALF · Leg 2") and the match total ("T-ALF · Total"). racecast has no rotation of its own, so the service switches by the clock of each live call. The total adds the stored results of the other legs, with their penalties, to the current leg's live points.
- Each live row's driver name is matched with the exact stages of `DriverMatchingService` (PSN ID, case-insensitive PSN ID, alias). A fuzzy or missing match never counts; the admin adds an alias.
- Team attribution and points come from `ScoringService`: transient results of the leg's matched drivers are scored with the phase's race scoring, attributed through the leg's lineups with the season-driver fallback. Drivers of neither team are left out. The fastest lap goes to the live `fastest` entry.
- The call runs read-only and writes nothing. Qualifying orders of the last few hours stay in memory.

### Result draft

- `POST /v1/result` stores the body as a draft per reference and race (`OPEN`, `CONFIRMED`, `DISCARDED`), together with the qualifying order remembered at that moment. A resend replaces the draft and reopens it.
- The answer is `pending` with the unmatched names or "Waiting for review" and a link to the review, or `stored` once confirmed. `GET /v1/result` answers the same status, 404 for an unknown pair.
- After the draft's commit CTC renders the provisional scores graphic of that revision in the background (one render at a time) and keeps it as `uploads/racecast/<draft>-r<revision>.png`. Both result answers carry `graphic_url` once the file of the draft's current revision exists; racecast fetches it with its key. The first POST answer usually has none yet, because rendering can exceed racecast's 5 s timeout; racecast asks for the status again until the graphic arrives. A draft with an unmatched name or a driver outside the leg's lineup gets no graphic. The graphic's team totals equal the live score of the same rows. A newer revision replaces the file of the older one, a discarded draft loses its files, and a restart or restore redraws the graphic of every open draft whose file is missing; a draft the admin confirmed before its graphic was drawn keeps none, because the saved rows may differ from the draft.
- Drafts live in `racecast_result_drafts` (V52): one row per race, the race id without a foreign key, a revision raised by every send, the stored classification and the qualifying order as JSON. A draft whose race a restore removed stays listed until it is discarded.
- At most 64 rows per send; a longer body is rejected as invalid.
- Confirm locks the draft row, rejects a draft that changed or was decided since the review opened, and saves in the same transaction.
- Review opens the leg's results editor prefilled from the draft: positions and fastest lap of exactly matched lineup drivers, qualifying from the remembered order; without one the qualifying positions stay as the editor shows them and a note asks for them. Unmatched names, fuzzy suggestions and drivers outside the lineup are listed above the form. Saving goes through `RaceService.saveResults` and marks the draft confirmed in the same transaction. Discard marks it discarded.

## Testing

- Security in `prod`: missing, wrong, revoked bearer; Basic credentials on `/racecast`; a key on `/admin`; no CSRF token needed; admin CSRF kept.
- Event: leg order, titles, bye, walkover, no legs, unknown and malformed reference, playoff reference.
- Live: score for a known order with lineups, qualifying from an earlier qualifying call, fuzzy name left out, driver of neither team left out, no database write.
- Result: first send, resend replaces, status call, unmatched names, review prefill, confirm marks the draft, nothing written before confirmation.
- Fixtures use the test prefix. The production format is pinned from racecast's own allowlist (`league_service.live_state`, `league_result.body`). racecast's `tools/league-replay.py` plays a recorded race against a running service for manual checks.
