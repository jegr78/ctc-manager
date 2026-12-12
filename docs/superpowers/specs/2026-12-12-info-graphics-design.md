# Info graphics

CTC posts a few static text slides each season: "Quick Facts" for the season announcement and the stream, plus "Lobby Host" and "Race Director" cheat sheets for race day. They were made by hand in Canva and looked different from the graphics the Manager renders. CTC Manager now stores the content of these slides per season, renders them in the design of its other broadcast graphics and posts them to Discord, racecast and the public website.

Work item: #510.

## Goals

- Any number of info graphics per season, each with an editable two-line title, footer tagline and bullet list.
- The same look as Settings, Lobby Settings, Lineups and Results, because all of them appear in the same streams and Discord channels.
- Two default sets (2026 from the Canva slides, 2027 from the Canva slides adjusted to the CTC Rulebook 2027), created only on explicit request.
- Output to PNG download, a Discord text channel, racecast and the public season pages.

## Non-goals

- Placeholders filled from season data (team count, matchday count). The figures are known before teams and phases exist in the Manager, so a placeholder would show wrong values. All content is plain text.
- Markup inside bullets (bold, nesting, paragraphs without bullet).
- A draft/public state. A saved graphic is usable at once.
- Clearing the Discord channel. The owner clears it at the start of a season.

## Anti-goals

- A season that silently shows default texts it never stored.
- Unreadable text because too much content was squeezed into the slide.
- A stream showing a race-day cheat sheet to viewers.

## Design

### Data

- New table `info_graphics` in the next free Flyway migration: `id` (UUID), `season_id` (FK, not null), `sort_index`, `title_line1`, `title_line2`, `footer`, `bullets` (VARCHAR 4300, one bullet per line), `slug`, `show_in_stream` (boolean, default false), timestamps.
- `slug` is derived from both title lines when the graphic is created (`quick-facts`) and never changes on rename, so the racecast URL stays stable. It is unique per season.
- Bullets have no identity of their own, so they live in one text column, not a child table. Empty lines are dropped on save.
- Backup schema 30 exports the table. Schemas 1 to 29 restore without info graphics; preflight rejects info graphic rows in older schemas, a missing season, duplicate slugs per season and field limits. A database unique constraint on season and slug keeps slugs unique, so the data audit needs no extra check.
- V54 also adds the nullable `discord_global_config.info_graphics_webhook_url` and `discord_post.info_graphic_id` (FK, `ON DELETE SET NULL`).

### Rendering

- `InfoGraphicGraphicService` extends `AbstractGraphicService` and renders `templates/admin/info-graphic-render.html` at 1920×1080 through `SandboxedHtmlRenderer`.
- Layout follows `lobby-settings-render.html`: dark header with gold accent, "Community Team Cup" and the season year on the left, the two-line title centered (line 2 in the muted colour), the CTC logo on the right. The body lists the bullets on the dark surface; the footer shows the tagline.
- A model class chooses the font size from bullet count and length and spreads the bullets evenly over the body. Below a minimum size the form rejects the content with a field error naming the overflow. The template stays logic-free.
- The graphic implements `TemplateManageable`, so the Template Editors page can override it with a custom HTML file.

### Admin

- Section "Info graphics" in the season workspace: list with thumbnails, editor with a Preview action that renders without saving, PNG download, up/down ordering, delete.
- "Create default graphics" offers the 2026 and the 2027 set; "Copy from season" copies another season's graphics. Both copy texts, sort order and the stream flag only, never Discord post references. Neither runs automatically, so test seasons and old seasons stay empty.
- Forms bind an `InfoGraphicForm` DTO and keep submitted values and field errors on validation failure. Native forms work without JavaScript.

### Discord

- New global field "Info graphics webhook" in `DiscordGlobalConfig` and the Discord configuration page. It points at a plain text channel (currently "Match Day Info"); the owner can change it at any time. Without it the post actions are disabled and say why.
- Each graphic is its own webhook message. "Post / Update in Discord" edits the stored message; when Discord answers that the message no longer exists, the Manager posts a new one and stores its ID. "Post all" posts every graphic of the season in sort order.
- Saving never posts. Deleting a posted graphic also deletes its webhook message, which the confirmation states.
- Posts reuse `DiscordPostService.postOrEdit` and its `discord_post` rows with a new `DiscordPostType` and a reference to the info graphic, and obey `OutboundPolicy` like the other posts.

### racecast

- Each leg of `GET /racecast/v1/event` lists, after the fixed `RacecastGraphics` entries, the info graphics of the leg's season with `show_in_stream` set, in sort order, named by their current title, served key-protected at `GET /racecast/v1/graphics/{race}/info-{slug}.png`.
- `InfoGraphicImageService` renders a PNG on first use and keeps it in `uploads/broadcast/info-graphics/<graphic>/<hash>.png`. The hash covers the season year, the content and the template, so an edit or a custom template leads to a new file and the old one is deleted. Deleting a graphic removes its folder after commit. Like the other generated graphics the files are not in backups; after a restore the next request renders them again, so no startup or restore redraw is needed.

### Website

- Seasons with at least one info graphic get an "Info" page. It shows every graphic of the season as HTML (title, bullet list, tagline) and links its PNG. Seasons without graphics have no page and no navigation entry.
- The page changes only with the next explicit site generation and Pages approval.

### Default texts

2026 (Canva slides, typos fixed): Quick Facts / Game On!, Lobby Host / Cheat Sheet, Race Director / Cheat Sheet with the bullets of the existing slides.

2027:

Quick Facts, footer "Game On!", stream flag set:
- Team vs. Team - 6 Drivers per Team in every Match
- 8 Match Days for the Regular Season (Mar - Nov, Summer Break in July)
- League Format set after the Sign-up Deadline
- Grand Final in December
- 1 Race per Match Day - 40 to 50 Minutes after 10 Minutes Qualifying
- Home Team decides the Match Day Settings (Car, Track, Start Type, Slipstream, Time & Weather, Multipliers for Fuel, Tyres & Refuel, Tyre Family, Available & Mandatory Tyres, Pit Stops)
- Common Car Pool of Categories & One-Makes - each Entry once per Team per Season

Lobby Host, footer "Cheat Sheet":
- Prepare and save the lobby settings (Rulebook §05)
- Private room named "CTC - 2027 - MD# - Team A vs. Team B"
- Open the lobby at the announced time and share the Room ID
- Start qualifying after the race director's announcement
- Start the race after the race director's announcement
- Save the replay after the race

Race Director, footer "Cheat Sheet":
- Check the lobby settings against the published match settings
- Announce the warm-up 5 minutes after the lobby opens (10 minutes practice)
- Announce the qualifying start and make sure everyone is ticked in
- Take screenshots of the qualifying result
- Announce the race start after qualifying (max. 2 minutes break)
- Save the replay and take screenshots of the race result
- Share all screenshots and the replay in the Discord match channel

Time values on the cheat sheets (warm-up after 5 minutes, at most a two-minute break) are recommendations for race day, not rulebook rules.

## Testing

- Unit: slug derivation, bullet parsing, font-size selection and the overflow limit, default sets.
- Integration: create, edit, reorder and delete, copy from season, backup export/preflight/restore for schema 30 and older schemas, racecast event listing and file serving, site page present only with graphics.
- Discord: WireMock tests pin the production webhook URL format for post, edit, 404-then-repost and delete.
- Visual check of the rendered PNG for both default sets on desktop and the admin section on mobile.
