# CTC Manager

**CTC Manager** is a Gran Turismo Team vs. Team League Manager — an admin application for managing racing leagues across multiple seasons.

The active season is unique. Deactivate the current season before activating another. Upgrading from a database with several active seasons keeps the newest by year and season number, with UUID as the final tie-breaker. Restore preview rejects archives with several active seasons before replacing data. Swiss leagues and individual Swiss groups rank teams with equal points by their wins against each other, then by median Buchholz, then by points difference; admin and public alltime driver rankings both include playoff results.

## Tech Stack

- Java 25, Spring Boot 4.x, Maven
- Thymeleaf (Server-side rendering)
- MariaDB (Production) / H2 (Development)
- Flyway (Database migrations)
- Google Sheets API v4 (Scorecard import)
- Playwright (E2E testing)
- Docker (Local + Production deployment)

## Features

- **Seasons & Matchdays** — League and Swiss-system formats with configurable rounds. Each season states its race distance in laps or minutes. By default a home team may use a car and a track only once per season; a fixed-car season can switch that limit off. All groups of a phase share their matchdays; the group of a match comes from its teams, a match needs two teams of one group, and a match can move to another matchday with its results. Matchday graphics show the group at each match and are also available per group. The phase roster keeps showing a replaced team below its successor
- **Team signup review** — A season can take team signups, one season at a time and with an optional closing time. The Signups page corrects, approves or rejects them and deletes rejected ones. An admin can add a signup that came another way, for any season and with its original date. An approval creates or reuses the team and puts it into the season with its managers, stewards and broadcasters. Discord announces new signups and helps to link people to server members. Teams sign up with a form on the public website
- **Teams & Sub-Teams** — Parent/child team hierarchy with sub-team lineups per matchday. The parent team can be set, changed or removed on the team page. A sub-team takes the logo and colors it lacks from its parent team. In a season a community enters either its main team or only sub-teams. A lineup names only the teams of its race; a driver of a sister team or of the parent team races for one of them
- **Drivers** — PSN ID tracking, season-team assignments, fuzzy name matching. The driver list shows teams and alternative PSN IDs and filters by team; "Find duplicates" lists profiles with similar names and leads to the merge preview. The race lineup offers a driver's alternative PSN IDs, so a past match can show the ID he used then. A driver races for one organisation per season: once he has a result for it that is neither a guest start nor a DNS, the app refuses every other organisation, and only a guest start entered in the race lineup remains. Sub-teams of one community count as one organisation, and so do a replaced team and its successor. Before that, moving his registration to another organisation needs an explicit confirmation. The driver page takes a driver out of a team's roster and brings him back; one with such a result stays registered and shows as "No longer active".
- **Team penalty points** — Record both complete penalty totals per race, offset their difference and floor official team scores at zero. Immutable corrections retain reasons and managers internally; driver points stay unchanged. See [Team penalty points](../../wiki/Team-Penalty-Points).
- **Driver disqualifications** — Record or clear a DSQ for one saved driver result. Race points shift to the following drivers, qualifying and fastest lap bonuses remain, and permanent internal history preserves the original position. Enter the separate 20 team penalty points manually. See [Driver disqualifications](../../wiki/Driver-Disqualifications).
- **Race Results & Scoring** — Position points (20-2), qualifying points (3-2-1), fastest lap bonus (2). Finishing and qualifying positions are unique per race and one driver holds the fastest lap; a rejected save keeps the entered rows. Every driver counts as finished unless marked DNF, DSQ or DNS: a DNF keeps the points of its position unless switched off, a DSQ gets none unless switched on, and a DNS has neither position nor points. Graphics, website and live board show the outcome instead of a position, and imports accept `DNS` and `11 DNF`
- **Error Pages** — Consistent CTC styling, status-specific guidance and a native return to seasons. A history button appears only after navigation from another local admin page; development exception details stay collapsed.
- **Standings & Rankings** — Season and all-time standings for teams and drivers. The admin has native season, phase and group navigation, labeled searches and keyboard sorting that preserves ranking positions across filters and pages. Driver rankings cover the entire selected phase. Admin and public site page through the tables after every matchday.
- **Playoffs and placement matches** — Knockout brackets for 2, 4 or 8 teams with one or two races per round. A placement match that was never held can be marked as not played, and both teams share the place. The size of a bracket can change until a match has results or a decision. Beaten teams can play on for 3rd place or for every place; these matches can be added to an existing bracket. A placement phase can hold its own bracket that starts at a lower place, such as 5th
- **Swiss Pairing** — Automatic round generation in the order of the standings, which break ties like Challonge: wins against teams with equal points, median Buchholz, points difference. Home and away matches stay balanced; manually create historical rounds and edit unprotected pairings in the phase/group workspace
- **Home and away** — In playoffs the better seeded team is at home in race 1. The match and the matchup page swap home and away by hand at any time, also after results; results and penalties stay with their teams, and track and car count for the new home team. A swap waits for open picks, unapproved picks, unconfirmed settings posts and running live scoring. New seed numbers, also corrected ones after the start of the bracket, turn undecided matchups without results, and the message names those that keep their sides; "Keep these sides" fixes a matchup by hand. An overwriting import never turns a stored race.
- **Scoring integrity** — Match metadata edits preserve quick scores. Teams, matchday and phase of a pairing are locked once it has results, a walkover or a quick score (the match edit page clears a quick score), and a quick score never replaces driver results. A team with matches stays on its phase roster, and a driver who moves to a sister team keeps his old team in the races he already scored in. Result and lineup changes share season locks; a concurrent MariaDB snapshot conflict asks the operator to reload. Race-scoring points and a phase's scoring assignment are protected once results exist. Create a new scheme for different points; historical mismatches appear in the read-only data audit.
- **Round and Matchup Workspaces** — Swiss round navigation, labeled quick scores and match links; playoff races show result counts once, with clear preparation and decision actions. New races are configured in the race editor.
- **Driver Sheet Import** — Reads PSN ID, nickname, team and alternative PSN IDs per season tab. Preview season choices and explain conflict and fuzzy-match decisions beside labeled controls. Tabs without a selected season are skipped; invalid rows stay visible for correction. The result names drivers who keep another team in the chosen season.
- **Driver Merge** — Review the source and retained target profiles, transferred records and removed duplicates before confirming. The preview explains permanent source deletion and PSN alias retention.
- **Power Rankings Editor** — Rank the teams before the season, after each matchday of the regular season and once at the end of the season. Playoff and placement matches use the ratings of the last matchday. Each stand keeps its own order, team ratings and subtitle, starts with the previous one and shows the teams of that time, a replaced team included. Reorder with buttons or drag-and-drop, sort by rating, save, and download a PNG. Team cards show the rating that belongs to their points and record. Saving also works without JavaScript.
- **Team Cards Workspace** — Select a season, review available and missing artwork, open full-size previews and download PNGs or a ZIP, with the current table or the points and record before a chosen matchday. Generation shows an inline status and prevents concurrent submissions; native forms and downloads work without JavaScript.
- **Graphic Template Editor** — Labeled HTML editor beside a responsive preview, inline loading and error messages, normal keyboard navigation and native save/reset forms. Preview samples support guest markers used by lineup and results graphics.
- **Data Import** — Guided source and destination selection with native required fields, inline matchday creation and cancellation of stale season requests. CSV upload and Google Sheets scorecard import with a driver matching preview, labeled assignment decisions and a persistent execution bar. Suggested matches and new-driver choices are submitted with the import. Stored results are replaced only after a confirmation that lists them, a playoff import needs only the matchup, and a file with one race of several asks which race it is
- **Lobby Settings Import** — Reads track, distance, weather, multipliers, tyres and, where the tab names it, the car from lobby settings spreadsheets into existing races. A preview lists every value and everything the sheet leaves open
- **GT7 Sync** — Scrape cars and tracks (with images) from gran-turismo.com, preview new entries with independent catalog filters and import selected items. Selection persists across filters and pages, with a live count and a persistent import bar. Missing images on existing tracks can be selected separately and loaded without recreating tracks or replacing supplied images. Import results report image updates and individual failures. Image downloads accept only HTTPS images from the GT7 website, without redirects and up to 15 MB. Official category and drivetrain metadata can be updated separately for existing cars. Candidate model years use GTPlus IDs, suffix corroboration and reviewed corrections; manual values and explicitly unknown years remain protected. Previews show source evidence and require a fresh review when source or local data changes.
- **Static Site Generation** — Generate a complete static website for GitHub Pages
- **Website Navigation** — Native menus with neutral current-page and season markers, Escape and outside-click dismissal, keyboard skip links and scrollable menus on small screens. Navigation remains usable without JavaScript.
- **Admin Navigation** — Current-page labels, a keyboard skip link and a mobile menu with focus containment, a close button, Escape support and focus restoration. Closed menus stay out of the focus order; navigation remains visible without JavaScript.
- **CTC Interface** — Black, white and grey styling with yellow branding, a neutral public landing page, keyboard-accessible navigation and mobile season and alltime standings with expandable statistics, matchday cards and expandable driver rankings and race results with full tables. Team and driver profiles present season statistics before detailed history. Playoffs provide expandable rounds and race results; the archive supports season search and chronological sorting. Team and driver directories offer labeled search and season filters with live counts and a reset action. Community links use fully clickable cards with explicit new-tab labels. The desktop admin includes a season workspace with contextual navigation, a phase-first overview with collapsible setup, accessible team dialogs, searchable season and team lists, driver status filters with keyboard sorting and pagination, searchable car/track catalogs with keyboard sorting and pagination, sectioned team/driver/car/track editors with labeled controls and visible validation errors, direct links from driver assignments, searchable scoring schemes with labeled position editors and preserved validation inputs, sectioned race setup with native car/track selections and contextual matchday editors, sectioned season/phase/group configuration with preserved validation context and labeled catalog assignments, sectioned playoff creation and responsive matchup seeding with labeled team/seed fields and frozen controls, grouped match metadata and roles with explicit forfeiting-team selection and reversible bye controls, pairing deadlines with field validation and matchday generation with group roster counts and preserved failed submissions, race/match details organized around preparation and results with grouped publishing tools, labeled lineups with guest validation and keyboard focus, matchday search/status filters and a persistent save bar for race results.
- **Team Cards** — Generate 1080x1920 team card PNGs with colors, logo, rating and standings, together with the background of the `/stats team` card
- **Race Attachments** — Upload files or link external resources to races
- **Public team signups.** Two requests without a login, `GET /signup/state` and `POST /signup`, tell the website whether a season takes signups and store them for review in the admin. They accept only the origin of the public website, 5 signups and 30 attempts per hour and client, and 3 MB per signup. The page `signup.html` of the generated site holds the form; it exists only while the public address of the application is configured.
- **Image formats.** Logos and all other image uploads accept PNG, JPEG, WebP and AVIF with at most 40 megapixels.
- **Docker** — Local development and production deployment with MariaDB
- **Season car pools** — Keep fixed car choices or build named category entries from local metadata. Combine alternative category/drivetrain/year clauses, preview eligible cars and overlaps, then freeze exact membership. Catalog changes preserve frozen choices; used pools cannot be reopened. Race setup selects an entry and one concrete frozen member. Saving consumes the whole entry for the effective home team that season. Native forms retain invalid inputs, concurrent selections serialize through the season, and unambiguous CSV/Sheets overwrites preserve configured race identities. Admin race summaries, public matchdays and settings graphics show the concrete car with its saved pool-entry label. Custom settings templates keep `carName` and can use optional `poolEntryLabel`.
- **Backup & Restore** — Export a full ZIP backup of all 62 entity tables, including exact seasonal pool snapshots, Discord state and the public URL slugs of older versions; restore via a preview-and-confirm import flow that accepts every schema version since 1, so older backups remain restorable
- **Channel Archive Dialog** — Labeled destination categories with channel counts, disabled full categories, keyboard focus and Escape/cancel support. A native inline form remains available without JavaScript.
- **Backup Workspace** — Separate export and restore panels, labeled current and backup row counts, a neutral archive preview and a clear replacement confirmation.
- **Data Audit** — Read-only check at `/admin/data-audit` for historical aggregates, pairings, phases, succession, playoffs, race settings, seasonal pool references, team signups and roster requests. It lists only records that need a correction or a decision: unknown car years and teams that share a short name with their parent are valid. Opening the audit changes no record. See the [Data Audit wiki page](../../wiki/Data-Audit).
- **Audit and Generation Workspaces** — Neutral audit summaries, category navigation and keyboard-accessible evidence tables; CTC-styled website generation with a review and publishing guide.
- **Race settings** — Time progression supports an explicit Equal Conditions mode, distinct from numeric 0x. The mode survives editing and backup/restore and appears in settings and lobby graphics. Custom settings templates can use `timeProgressionDisplay`.
- **Discord match-channel permissions.** New Manager-created channels explicitly allow application commands for the participating team roles and verify the saved grant. Existing and manually linked channels retain their permissions. Command registration and production activation remain explicit.
- **Incident reporting.** Management confirms a regular or playoff reporting deadline. The private `/incidents` workflow selects the concrete race and involved drivers from its lineup, including guests, then saves reports after review and confirmation. Missing lineups require management setup; changed lineups require a new review. Reporters can retrieve their own cases, edit prefilled saved values or withdraw before cutoff; original attribution and immutable history remain stored. Withdrawn cases are labeled in private history and excluded from post-deadline disclosure. First submissions queue a detail-free receipt. After cutoff, active frozen reports receive linked match and private stewards threads, with the reporting party and complete incident facts. The stewards destination and allowed staff roles are configured explicitly. For actual post-cutoff disclosure, the bot grants missing match-channel visibility, history and thread participation to those staff roles before posting public discussion. Other channel permissions stay unchanged. Successful delivery steps remain stored through partial failures; uncertain results and restored work require verified management recovery. Management opens permanent cases with report and ruling history, saves local drafts and explicitly publishes a reviewed version into the known match thread. Corrections require a reason and preserve the known ruling message; results and scores remain unchanged. New disclosure envelopes retain frozen pairing and concrete race labels. The read-only data audit also locates overdue open windows, ambiguous shared roles and failed, uncertain or partial delivery without revealing report content. Command registration and activation remain explicit operator actions; follow the [first-time setup](../../wiki/Discord-Integration#first-time-setup). See [Incident Reporting](../../wiki/Incident-Reporting). New disclosure threads use contextual titles, compact lossless case references and bold report labels. Technical delivery markers use a small spoiler footer; previously captured disclosures keep their exact historical format.
- **Recorded incidents.** An admin can record an incident with its stewards' ruling for any race without Discord: on the race, match and playoff matchup page under "Incidents", or many past ones at once from a JSON file under Import. Decided incidents appear on the season's Incidents & rulings page, open ones stay in the admin area. Recording one changes no result and posts nothing. See the [design](docs/superpowers/specs/2026-12-28-incidents-by-hand-design.md).
- **Confidential team picks.** Private Discord dialogs, immutable history and management review keep approval separate from explicit publication. The Gateway defaults off and an open matchday opens its targets; follow the [first-time setup](../../wiki/Discord-Integration#first-time-setup). Current backups preserve bindings, private history and confirmed field masks, with the documented defaults for supported earlier schemas.
- **Discord Integration** — Per-match Discord channels with structured posts (team cards, settings, lineups, schedule, results, match preview, matchday overview, power rankings, standings), forum-thread linking for race-results + standings, auto-edit on schedule/preview changes, pre-flight gates and stale-detection signals. See [Discord Integration wiki page](../../wiki/Discord-Integration) and [`docs/operations/discord-integration.md`](docs/operations/discord-integration.md).
- **Private team channels** — Bind each organisation's shared channel to its parent team so it serves all its sub-teams, and inspect outgoing Gateway health under Discord Config → Private team picks. Current private-channel access controls team authority. Command registration is an explicit management action, and the consumer defaults off until the operator enables it.
- **Team role required.** `/picks` and `/lineup` answer only members who hold their team's Discord role, set on the team or inherited from its parent organisation. Set these roles before activating the bot; a member without one gets "Picks and lineups need your team's Discord role." `/roster` also needs the Team Manager role, which is entered in the Discord configuration.
- **Private picks dialogs** — The `/picks` workflow offers home-race selection, searchable track catalogs and category-first vehicle selection. Each catalog page has at most 25 choices. Explicit One-Makes resolve their fixed car; categories show their eligible members. Replace picks prefills the latest saved values. Race setup and dependent mandatory-tyre choices use separate steps. Review the full summary before confirming. Authorized channel members can retrieve the latest saved revision; unfinished drafts expire after 30 minutes and never replace it. Collection needs the explicit Gateway opt-in and an open matchday.
- **Layout time and weather options.** Edit a track to maintain its ordered times of day and verified rain availability. Discord uses a required time selection for that layout; unverified layouts keep clearly labeled manual entry. Existing submissions retain their saved values. The shared reference lists S01–S18 and C01–C06, plus R01–R08 for verified rain layouts. GT7 Sync previews reviewed GTPlanet defaults offline, with optional source refresh, explicit layout mappings and protection for manual edits. See [layout setup](docs/verification/track-environment.md). Discord picks first choose Preset or Custom weather. Preset uses one code; Custom uses 6–8 ordered slots with repeats and `?` for Random. Saved selections can be kept or corrected one slot at a time.
- **Car and track image galleries.** The car and track editors hold any number of larger pictures next to the thumbnail. Upload several PNG, JPEG, WebP or AVIF files at once, each up to 10 MB and 40 megapixels, with a kind (studio, scene, cockpit or other for cars; background, layout or other for tracks) and an optional label. Reorder and delete them with native buttons. Backups include the files; the data audit lists images whose file is missing. Cars with a GT7 ID can load all official GT7 car shots with one button; a repeated load replaces changed GT7 shots and keeps your own uploads. The car list loads them for every car still without GT7 images as a background run with live progress and a stop button; a full catalog adds roughly 550 MB to uploads and backups. The car and track lists load only the thumbnails of the visible page. Tracks can load their layout map from [GT-Engine](https://gt-engine.com/gt7/tracks/track-maps.html), one track at a time or all at once from the track list; the gallery credits GT-Engine as the source, and a comparison reports when GT-Engine lists new or removed layouts.
- **Trailer music and track short names.** The Music page under Tools stores MP3 files (up to 20 MB) with title, artist and an optional credit line for future matchday trailers. Every track can be played on the page, and its texts can be edited. The suggested YouTube text names title and artist, followed by the credit. Tracks can carry an optional short name such as "SPA", which trailers show large above the full name. Backups include the music files.
- **Matchday trailers.** Every matchday and every playoff round has a Trailer section. It lists what is still missing, usually with a link to fix it: pairings without an opponent or races, incomplete race settings, track logo, background or layout map, car scene and studio images, music. Once nothing is missing, "Render trailer" builds a 1080p MP4 in the background with the chosen or a random music track: intro, pairings, then track, car and settings for every race, and the "GAME ON!" outro. In a season with groups, the scenes and the YouTube text name the group of each pairing. The section offers the video, a ZIP of all PNG layers and a suggested YouTube title and description with the music credit. A new render replaces the previous trailer only when it succeeds.
- **Car cutouts.** The car gallery creates a cutout of the car from its first studio image with one button. A segmentation model runs inside the application, without any online service, and the result appears in the gallery as an automatic cutout. Delete it or upload your own PNG, WebP or AVIF cutout and sort it first to replace it.
- **GT7 lobby category.** Internal race details, pick review and lobby graphics show the selected car’s structured Gr.1, Gr.2, Gr.3, Gr.4 or Gr.B classification. Other and unknown classes show a dash, regardless of custom season pool names. Regenerate graphics explicitly after changes.
- **Matchday pick windows.** Prepare matchdays while closed, then use the central opening switch in the matchday workspace. Only open matchdays appear in Discord `/picks`. A matchday deadline applies to every match unless management sets a match-level exception for both races. Completed matchdays close automatically; clearing results does not reopen them. Controls are available independently of Discord announcements, and the filtered review overview links back to its matchday.
- **Social media share kit.** Matchday pairings, matchday results, single match results, standings and power rankings come as a 16:9 graphic for X, Facebook and Bluesky and as a 4:5 portrait for Instagram and YouTube Community, with proposed English post texts per platform to copy. You post by hand.
- **Share buttons.** With a public site URL configured, every public page ends with links to share it on X, Facebook, WhatsApp, Reddit and Bluesky, plus the phone's share menu and a copy button. Shared links show the CTC preview card. The buttons load no third-party scripts.
- **Public calendar.** The public website has a Calendar page with the events of the CTC Google Calendar in the visitor's timezone: the next event with a countdown, the upcoming events, a month view and subscribe links. The home page shows the next event below its header and moves on to the following one when it has ended. Match events link to their matchday or playoff page. Configure it with `ctc.site.calendar.*`.
- **Broadcast links.** Every match, in the regular season, the playoffs and the placement matches, can carry a stream link and a streamer. The public website shows "Watch the broadcast by …" on the race cards, in the bracket and in the race history of the drivers, before the match for the stream and afterwards for the recording. Only http and https addresses are accepted; the data audit lists older entries that are none. Backup schema 41 (V73) carries both fields of playoff and placement matches; older backups restore without them.
- **Community links.** The Community links page under Tools maintains the Links page of the public website: add, edit, delete and order links with a name and an http or https address. Changes appear after the website is generated and published. Migration V74 took over the former configuration `ctc.site.links`, which no longer has an effect; backup schema 42 carries the links.
- **Driver and team directories.** The Drivers and Teams pages of the public website show alltime figures in columns, such as points, races, wins, fastest laps and poles, or matches, win rate and titles. Search, season filter and paging with 25 rows keep long lists readable, and the address keeps the current page. Links to single seasons are on the career pages.
- **Statistics page.** The public website has a Statistics page over all seasons and one per season, chosen from a list and addressed as `statistics.html` and `season/<id>/statistics.html`. It counts every race driven, playoffs included and walkovers left out: car categories, time of day and weather, mandatory tyres, countries, manufacturers, the leading drivers, the best drivers and teams per category, and searchable lists of cars and tracks whose rows unfold to their races.
- **Career profiles.** The public website has an alltime page for every driver and team with their career figures and one row per season, linked from the directories, the alltime tables and alltime `/stats` answers. Seasons, matchdays, groups, teams and drivers are addressed by ID (`season/<id>/matchday/<id>.html`, `driver/<id>.html`), so no rename breaks a link.
- **Public stats command.** `/stats driver` and `/stats team` answer driver and team statistics in every Discord channel, alltime unless a season scope is chosen, with a button to share an answer in the channel, once the operator sets `DISCORD_STATS_ENABLED` and registers `/stats` and `/teamcard`; they use the same Gateway connection as private picks. Drivers get a card with their figures, teams one in the design of their Team Card. `/teamcard` shows the newest card of a team. Each member gets one answer every ten seconds.
- **Info graphics.** Each season can hold text slides such as Quick Facts and the Lobby Host and Race Director cheat sheets, rendered in the design of the other broadcast graphics. The Info graphics section of the season workspace edits title, bullets and footer, previews and downloads the PNG, orders the slides and creates them from the 2026 or 2027 default set or from another season. Each slide posts as its own message through the info graphics webhook and later posts update that message. Slides marked "Show in stream" appear in racecast, and the public site shows a season's slides on its Info page.
- **Live scoring.** Admins enter live positions per race, arrange them with arrows or by dragging, or take them from racecast telemetry, and CTC scores them as provisional points next to the saved races. A public link per pairing (`/live/<token>`, revocable) shows the live board without login, and the racecast widget shows the same provisional score. The results editor prefills a race from the live positions.
- **racecast league service.** racecast broadcasts load a match by the reference on its match or playoff matchup page, or pick it from the pairings starting between yesterday and two weeks ahead, and list the pairing's races. During a race the stream shows both teams' live points from CTC's own scoring, switching between the current race and the match total when a pairing has several races; after a race racecast sends the classification as a draft that an admin reviews and saves in the race's results editor, and CTC answers with the provisional scores graphic for the broadcast. The event also lists every broadcast graphic CTC has generated for the race (overlay, lineups, race info, lobby settings, the matchday's or playoff round's matchups and schedule, the season's power rankings and regular season standings), so racecast takes them from CTC instead of Sheet links. Issue a key per racecast profile under Integrations → racecast, which also shows the service URL to enter in racecast; the site stores only its hash, and revoking it rejects that profile at once. See [racecast](../../wiki/racecast).
- **Private lineups.** Teams submit each race's lineup with `/lineup` in their private channel once the race's settings are published, until one hour before the start. The season's drivers per team sets the size. The dialog lists every driver the team registered or submitted this season. "New driver" searches all known drivers, earlier PSN IDs included, and offers similar names before it proposes a new one. A driver fields for only one team of an organisation per matchday. Management reviews and applies submissions under `/admin/matchday-lineups`, which replaces only that team's race lineup and registers drivers without a team this season for the main team. After the deadline only management corrects, with a reason.
- **Roster requests.** Team managers maintain the drivers of their team for the active season with `/roster` in their private channel: add, remove and bring back drivers and report a new PSN ID. The bot says at once what a change would do and refuses impossible ones. Nothing changes until management decides on the Roster requests page, one by one or several together; a driver who is registered for another team moves only after a separate confirmation. The bot tells management about new requests and the team about each approval or rejection with its reason. See the [setup](docs/operations/discord-integration.md#roster-requests).
- **Team roles for drivers.** A driver linked with a Discord account gets the role of the team when he joins its roster in the active season and loses it when he leaves. Management links accounts when approving a driver, on the driver page or for a whole team at once; a name that fits exactly one member is filled in, and nothing is linked without a click. Team managers and contacts keep their role. See [team roles of drivers](docs/operations/discord-integration.md#team-roles-of-drivers).
- **Race start times.** Race starts are stored in UTC. The admin pages show and edit them in your browser's time zone (UTC without JavaScript), graphics show London time and Discord shows each reader's local time. Lineup deadlines and incident deadline defaults now follow the actual start; before this change they came one hour early. Backups from older versions convert their London times on restore.
- **Picks management review** — Review exact revisions and their history from race or matchday workspaces. Return corrections and approve complete picks atomically. Returned picks still require an open matchday and an unexpired effective deadline. Differing internal settings require explicit replacement consent. Approved picks are locked for the team until management returns them; the race keeps its setup until the next approval. Management can edit the race settings at any time in the race editor; publication remains separate.
- **Pick publication** — Existing settings, lobby and explicit preview controls capture the stored race setup. Until a race is finished, public pages show only confirmed disclosed fields; lobby-only output keeps the car withheld and later edits remain private. Unconfirmed Discord deliveries have a native verification/retirement screen.
- **Discord Role Selection** — A labeled native selection works without JavaScript. Optional search filters roles by name or ID, preserves the selected role and retains saved IDs missing from the cache.
- **Create Discord webhooks.** Discord Config creates the webhooks for announcements, race results, standings and info graphics through the bot, or reuses the bot's existing one. It checks server and channel type first, replaces a stored webhook only after confirmation and posts no message.
- **Discord Workspaces** — Sectioned configuration with saved-setting test guidance, neutral missing-field hints and explained connection/cache actions. Recorded posts have native season, match and type filters, readable timestamps and keyboard-accessible tables.

> **Note (v1.13):** Per-match Discord channels with structured posting workflows are now available
> under `/admin/matches/{id}`. The setup order and daily use are on the
> [Discord Integration wiki page](../../wiki/Discord-Integration). Bot registration, permissions, error messages and
> token rotation are in [`docs/operations/discord-integration.md`](docs/operations/discord-integration.md).

## Backup & Restore

v1.10 introduces a full database backup/restore feature accessible via `/admin/backup`.

### Export

1. Navigate to `/admin/backup` in the admin sidebar.
2. Click **Export Backup** — a ZIP file (`ctc-backup-<ISO-instant>.zip`) downloads immediately.
3. Store the ZIP in a safe location. Each export captures all 62 entity tables (including Discord global config, idempotency tracking and the public URL slugs of older versions).

### Import

1. Navigate to `/admin/backup` and upload a ZIP via **Import Backup**.
2. Review the preview: per-table row counts (current vs. backup) and whether the archive has the current schema version or an older supported one.
3. Check the **I understand** confirmation and click **Execute Import**. The database is replaced atomically.

> **Schema-Version lock:** The import rejects a backup whose schema version is unknown to the running application before it
> writes anything. Schema 4 also validates pool references. Each preflight check retains at most 100,000 rows.

### Recovery

If an import fails or you need to revert, see [`docs/operations/import-runbook.md`](docs/operations/import-runbook.md)
for step-by-step recovery from `data/<profile>/import-backups/<ts>/` (containers: `/app/data/import-backups/<ts>/` in the `ctc-data` volume).

> **Note (v1.11):** Recovery storage is now profile-isolated to `data/<profile>/import-backups/` (e.g., `data/dev/import-backups/` or `data/prod/import-backups/`). Pre-v1.11 artifacts under `data/.import-backups/` remain in place and are not migrated automatically.
>
> **Note (v1.12):** Google Sheets / Calendar API errors during driver-import or calendar-event creation now surface a categorized error badge (Transient / Auth / NotFound / Permission) with actionable hardcoded messages. Operator setup, error-category reference, and troubleshooting steps are documented in [`docs/operations/google-integration.md`](docs/operations/google-integration.md). Milestone PR #129.

A phase can enable "Tie-break by race winner": a tied match or playoff matchup goes to the team whose driver wins the first race with driver results, after disqualifications. The win counts with the phase's full win points; scores stay tied and views and results graphics show a TIE-BREAK marker. The setting locks once the phase has a scored pairing, and a tied quick score is rejected in such a phase. Backup schema 28 carries the setting and the decisions.

Walkovers award the phase's race points for positions 1–6 once per match, without qualifying or fastest-lap bonuses. CTC Standard produces 81:0. Drivers receive no individual credit; retained results remain historical evidence and return to ordinary calculations when the walkover is cleared. Admin/public views and graphics share this score. Regeneration and publication remain explicit.

Regular-season walkover backups retain the forfeiting team and saved scores. Imports also accept the historical embedded-team reference, using only its ID. Invalid walkover references are rejected before live data is deleted; the read-only Data Audit reports inconsistent pairing markers.

### Full Guide

See the [Backup & Restore wiki page](../../wiki/Backup-and-Restore) for the step-by-step export
workflow, import workflow, schema-version explanation, and recovery procedures.

## Seasonal categories and one-makes

In the season editor, select **Categories and One-Makes**. Add a category with the existing
category, drivetrain and exact-year filters, or choose **One-Make**, apply the entry type,
and select a specific catalog car. Both types share the same season pool. The editor lists
**Categories** and **One-Makes** separately.

For the 2027 example, create eleven category entries: Gr.1 Hypercars with five alternative
year clauses for 2021–2025; Gr.1 LMPs for 2016; Gr.2 Super GTs separately for 2016 and 2008;
Gr.3 FR and MR; Gr.4 AWD, FF, FR and MR; and Gr.B. Each alternative still requires its GT
category. The labels “Hypercars”, “LMPs” and “Super GTs” describe the intended pool; review
the matching models in the preview because those labels are not additional catalog filters.
Add the ten individual models from the season rules as One-Make entries using their car IDs.

Review the preview and freeze the complete pool before accepting picks. Each entry must have
at least one car and entries cannot overlap. A One-Make snapshot contains exactly its selected
car, including when that car has no category metadata. Later catalog changes do not replace the
snapshot. The home team selects one concrete member car, and every driver uses that same car.
Each category or One-Make entry is available once per home team across the entire season,
including playoffs. Pending picks retain the existing reservation rules.

Backup schema 13 preserves team penalty history, One-Make definitions and their exact frozen members. Schemas 1–11
remain importable; older entries keep their category definitions. Import rejects missing cars,
mixed definitions and inconsistent One-Make snapshots before any database wipe.

## Tyre selections

Each race uses either Racing or Sports tyres. Both offer Hard, Medium and Soft. Racing also offers
Intermediate and Wet automatically whenever Racing is selected; neither can be deselected or mandatory. Mandatory compounds may be
empty and otherwise must be dry members of the available selection. Sports requires the CTC 2027
rules profile and a frozen, explicitly defined One-Make entry with its concrete car. A category
with one member remains a category. Racing stays available for One-Makes.

Native race forms and the private pick wizard enforce the same policy.
Select dry compounds from one family. Mandatory choices follow the selected available dry compounds.
The private wizard asks for mandatory tyres afterwards; native forms update them immediately with
JavaScript or through **Update mandatory choices** without it. The race form uses checkboxes, says in one line what is chosen and has a button for all racing tyres with none mandatory. After a save it names the settings that are still empty. Refresh after changing a pool entry. Saving does not
publish settings. Lobby graphics show the actual family; custom lobby templates can use
`v.tyreFamily`, and settings templates can use `tyreFamily`. Existing compound-text variables retain
their saved strings. Withheld public fields remain withheld.

V37 widens typed available-tyre storage to 12 characters. Backup schema 15 restores both families
and all five Racing compounds, with entry permissions checked before wiping live data. Schemas 1
through 14 retain their original typed RS/RM/RH contract; historical native text such as `All` or
Intermediate/Wet remains compatible. Equivalent native selections preserve exact saved text and
fingerprints. The read-only audit reports known invalid settings without rewriting history.

## Planning private picks

Management opens a planned matchday for picks before teams agree their individual race dates.
The matchday deadline and any explicit match override still apply. Every unfinished race of an open
matchday is a target; seasons need no separate activation.

## Season lobby rules

Existing and newly created seasons use **Previous CTC rules** until management explicitly selects
**CTC 2027** under **Edit season → Lobby rules**. Select the profile before configuring races,
collecting private picks or preparing a publication. Any saved setup, private selection history
or publication attempt freezes the profile, including failed or retired attempts. Season metadata
can still be edited.

The previous profile keeps the checked grid start, Real race slipstream and Flag Rules Off.
CTC 2027 lets the home team choose the checked grid start or Rolling Start and Real or Weak
race slipstream. Flag Rules are On. Both profiles retain ten-minute qualifying without a one-shot
restriction, qualifier slipstream Off and the other existing fixed CTC settings. The lobby screenshots
identify available fields; their selected sample values do not change those rules.

Choose start type and race slipstream in the native race editor or private pick wizard. Management
reviews and corrections carry the same values. Forms opened before a permitted profile change
require a reload; **Refresh choices** explicitly loads the current race context without saving.
Saving or approving settings does not publish them. Existing explicit publication actions capture
immutable content, and public output reveals only confirmed fields.

Backup schema 14 preserves the profile and race choices in settings, private revisions, corrections
and publication captures. Schemas 1 through 13 restore the previous profile and its exact original
fingerprints, publication hashes and masks. Current archives require explicit valid choices and
are validated before any wipe. The read-only audit reports inconsistent lobby rules separately.
Custom settings/lobby templates can use `lobbyRulesProfile`, `startType`, `slipstream`, `flagRules`,
`qualifyingMinutes` and `qualifierSlipstream`. Unknown custom-template coverage discloses no new fields.

## Team penalty points

Open a race and select **Team penalty points** after entering the final driver classification.
One retrospective penalty second equals one additional team penalty point. Enter both complete
team totals and an internal correction reason. For gross points `80:70` and penalties `20:10`,
the net deduction is `10:0` and the official score is `70:70`. Offset the complete totals first,
then apply a zero floor to each official score. Driver points remain unchanged.

Each race is adjusted separately before match/playoff aggregation. Corrections and zero resets
retain their immutable history. Later result edits or an unambiguous CSV/Sheets replacement
retain the penalties and use current driver points. A decided playoff must be explicitly reopened
before correction. Permanent history prevents ordinary deletion, participant reassignment and
manual quick-score replacement or conversion to a walkover, including after a zero reset.

Official totals feed standings, winners, alltime team statistics and results views. Regenerate
existing result/provisional graphics and the public site, then explicitly publish the correction.
Saving penalties sends no Discord message. Public output contains numerical adjustments; reasons
and manager identities remain internal. Schema 13 validates and restores all correction revisions;
legacy schemas 1 through 12 import without penalty history. The read-only audit reports invalid
history and skips unsafe aggregate comparisons.

## Quick Start

```bash
# Development (H2 in-memory, port 9090)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev

# Development with GT7 demo data (cars, tracks, images)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev,demo

# Local feedback for the changed behavior; complete verification runs in CI
./scripts/test-feedback.py unit PickDeadlinePolicyTest

# Docker (App + MariaDB, port 8080)
docker compose up --build -d
```

Manual standings PNG previews are generated explicitly with
`./mvnw -Dtest=StandingsGraphicPreview test`. The generator in `src/test/java/org/ctc/tools/`
uses isolated H2 fixtures with outbound integrations disabled and writes three images into
`.screenshots/`. Its name keeps this visual inspection tool outside normal test discovery.

## Playwright Setup (Team Cards + E2E Tests)

Playwright needs a Chromium browser installed locally for team card generation and E2E tests.

### Install Chromium

```bash
# All platforms (macOS, Linux, Windows) — via Maven:
./mvnw exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"
```

This downloads the Chromium binary to the platform-specific cache directory:

| Platform | Cache Location |
|----------|---------------|
| macOS | `~/Library/Caches/ms-playwright/` |
| Linux | `~/.cache/ms-playwright/` |
| Windows | `%LOCALAPPDATA%\ms-playwright\` |

### Linux: Additional OS Dependencies

On Linux (Debian/Ubuntu), Chromium requires native libraries:

```bash
# Install dependencies (via Playwright)
./mvnw exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install-deps chromium"

# Or manually (Debian/Ubuntu)
sudo apt-get install -y libnss3 libatk-bridge2.0-0 libdrm2 libxkbcommon0 \
    libgbm1 libpango-1.0-0 libcairo2 libasound2t64 libxshmfence1
```

macOS and Windows include these dependencies natively — no extra setup needed.

Private GitHub Pages publication uses the existing Generate Site workspace. Review an immutable snapshot and explicitly approve publication. The host publisher keeps its GitHub token outside the app container. See [Pages setup and recovery](deploy/guides/pages.md).

### Permanent private deployment

Use the [operator runbook](deploy/guides/operations.md) for daily operation, updates and recovery.
The [acceptance record](docs/deployment/acceptance.md) lists measured evidence and remaining checks.
Run all deployment fixtures with `bash deploy/tests/acceptance.sh`.

Use [the host setup guide](deploy/guides/host.md) to provision the dedicated CachyOS account,
rootless startup and private Tailnet HTTPS on 9443. Setup checks existing ownership, subordinate
IDs, memory support, backup-device identity and port conflicts before changing CTC resources.
It preserves every unrelated Serve/Funnel route. Port 443 carries only CTC's public Funnel routes `/live` and `/signup`, which the operator opens; `deploy/guides/host.md` lists the ports this project uses or depends on.

The versioned production recipe in [deploy/README.md](deploy/README.md) runs an authenticated
CTC app and MariaDB under a dedicated rootless Docker user. It pins images by digest, binds
only loopback ports (app 9092, actuator health and Prometheus metrics 9190, MariaDB exporter 9191)
and validates private configuration before operating the stack.
Release assets include a deployment archive and checksum inventory. This recipe is separate
from the existing local and external-database Compose files. Host provisioning, backups and
updates use verified release bundles. The Box is authoritative; the retired Mac app stays stopped.
Recovery units and in-place restore are documented in [the recovery guide](deploy/guides/recovery.md).
Nightly restore proofs retain production authentication, force integrations off and publish no
host port. [The deploy guide](deploy/guides/updates.md) describes `ctc-manager deploy`, which
writes an update unit, starts the release and rolls back by itself on failure. A release never
deploys on its own. The private Manager remains a single-admin application.

### Docker

The root `docker-compose.yml` exposes the app on `127.0.0.1:8080` and MariaDB on `127.0.0.1:3307`. Its example credentials are for local development. Remote access requires an explicit binding override and individual credentials. Image replacements retain the old file until the database transaction commits and remove new files when it rolls back. An unknown commit outcome retains both files for review.


The Dockerfile installs Chromium with its matching system dependencies and runs a non-root
screenshot check during the image build.

Both Compose files keep all application state in two named volumes, so recreating the `app`
container loses nothing:

| Volume | Mount | Content |
|---|---|---|
| `ctc-data` | `/app/data` | `uploads/` (images, attachments, custom graphic templates), `site/` (generated website), `backup-staging/`, `import-backups/` (pre-import recovery archives) |
| `ctc-logs` | `/app/logs` | Log files |

The `docker` and `prod` profiles point `app.upload-dir`, `ctc.site.output-dir` and both
`app.backup.*` directories below `/app/data`. The uploads directory must not be a mount root:
a backup import replaces it by renaming it next to the recovery archive.

Upgrading from the earlier layout needs one copy of the uploads; the website is rebuilt by the
next generation run.

```bash
# prod: older images kept uploads in the container layer, save them before replacing the container
docker compose -f docker-compose.prod.yml cp app:/app/data/dev/uploads ./uploads-rescue
docker compose -f docker-compose.prod.yml up -d   # with the new image
docker compose -f docker-compose.prod.yml cp ./uploads-rescue/. app:/app/data/uploads/
docker compose -f docker-compose.prod.yml exec -u root app chown -R ctc:ctc /app/data/uploads

# docker: copy the former ctc-uploads volume into the new ctc-data volume
docker compose up -d
docker run --rm -v ctc-manager_ctc-uploads:/from:ro -v ctc-manager_ctc-data:/to alpine \
  sh -c 'cp -a /from/. /to/uploads/'
```

The old `ctc-uploads` and `ctc-site-output` volumes stay on disk until you remove them.

## Development

### OpenRewrite (developer-invoked refactoring)

CTC Manager wires the [OpenRewrite](https://docs.openrewrite.org/) Maven plugin
into a dedicated `rewrite` profile, NOT the default `verify` lifecycle. Recipes
are run on demand by the developer and never as part of CI — this avoids any
risk of silent in-place source mutation during a build.

The active recipe set is defined in [`rewrite.yml`](./rewrite.yml). Today it
activates only `org.openrewrite.staticanalysis.CommonStaticAnalysis`.

Workflow:

```bash
# 1. Preview changes (writes target/rewrite/rewrite.patch if non-empty)
./mvnw -Prewrite rewrite:dryRun

# 2. Inspect the patch file — confirm no Lombok-entity false positives
cat target/rewrite/rewrite.patch

# 3. Apply the recipes to source files in place
./mvnw -Prewrite rewrite:run

# 4. Review with git diff, then commit normally
git diff
```

Without `-Prewrite` the plugin is not on the build, so a plain `./mvnw verify`
adds zero overhead.

## Documentation

See the [Wiki](../../wiki) for detailed documentation on architecture, features, setup, and configuration.

## Test Performance

Current measurements and historical optimisation results are documented in [`docs/test-performance.md`](docs/test-performance.md). Earlier baselines describe older suite sizes and are not current build-time guarantees. The build-performance initiative is tracked in [#369](https://github.com/jegr78/ctc-manager/issues/369).

The full-site generation integration suite is `SiteGeneratorFixtureIsolationIT`. It preserves the 86 original scenarios and adds a consecutive-scenario isolation regression. Every scenario cleans its owned database graph and restores the previous active-season state and singleton settings. The original `SiteGeneratorServiceIT` remains a separate suite. This prevents later scenarios from regenerating earlier fixtures.

MariaDB integration tests require Docker and `-Ddocker.available=true`; CI enables that flag. Existing optional local container-reuse guidance remains in [`docs/test-performance.md`](docs/test-performance.md#perf-04-testcontainers-reuse). Fixture isolation does not change the container lifecycle or enable reuse automatically.

Automated Maven tests retain seeded fixture data but disable the incidental website render at every application startup with `app.seed.generate-site=false`. Normal dev startup keeps its existing default. Explicit generation tests still render the real website. Per-fork initialization/cache counters are included in CI test artifacts. See [test startup measurements](docs/test-startup-overhead.md) for evidence and lifecycle boundaries.

The shared Box uses CI-first verification: run only bounded focused checks locally. `scripts/test-feedback.py` uses one test fork and explicit unit, integration or browser selectors; integration/browser modes require associated `--unit` tests. It rejects deferred Failsafe failures and stale reports, records source identities and labels focused evidence. Complete exact-head CI retains every test and coverage/security gate. Do not start routine local full builds or alter the separate CPU/RAM-limit setup. Full mode remains available for an explicit request or an agreed resource-qualified environment. See [local verification](docs/local-verification.md).

## Dependency and security checks

Renovate proposes current stable dependency updates, including majors, without a dashboard
approval gate or PR throttling. Patch automerge retains required CI checks. CodeQL runs daily
and reports unresolved HIGH/CRITICAL findings as failures on scheduled/manual scans. See
[dependency update policy](docs/security/dependency-updates.md) for alert coverage and operations.
The MariaDB JDBC connector has an explicit version so Renovate can update it independently
of the Spring Boot BOM. A runtime dependency check rejects its known vulnerable versions.

Scheduled local backups and the two-daily/one-monthly retention are described in the
[backup runbook](deploy/guides/backups.md). One user timer runs backups; errors stay in the local journal.

## Driver disqualifications

Choose the status **DSQ** while entering results and give an internal reason, or select **Review DSQ**
beside a saved driver result. The editor can also let the driver keep the race points of that position.
Choose **Disqualified (DSQ)** or **Classified** and record an internal reason. DSQ otherwise removes only
race-position points and advances the following drivers for race scoring. Qualifying and fastest
lap bonuses remain. The editor retains the original finishing position; public results, default
graphics and driver history show DSQ or the effective position. A DSQ does not count as a driver's
best finishing position.

Each correction reaggregates match and playoff totals immediately. The separate 20 team penalty
points are entered manually as part of the team's complete total. No DSQ action changes those
saved totals automatically. Reopen a decided playoff before correcting its results, regenerate
existing graphics and the public site, then explicitly publish the correction.

Native result edits preserve result IDs, DSQ status and history. Results-only CSV and Sheets
imports reject history-bearing targets before mutation. Permanent evidence also prevents ordinary
result/guest deletion, participant reassignment, source-driver merging and quick-score replacement,
even after clearing a DSQ. Native forms reject stale revision, result-fingerprint and restore tokens.
Correct duplicate finishing positions before recording a DSQ; unrelated historical gaps remain.

V38 and backup schema 16 add the result flag and the 48th entity table. Typed backup/restore retains
exact ownership, revision IDs, reasons, actors and microsecond timestamps. Schemas 1 through 15
default missing flags to false without inventing history. Both staging and execute validate DSQ
state and history before deleting live data. The read-only Data Audit reports inconsistent evidence
with record IDs; it never repairs history or discloses internal reasons in public output.

V39 and backup schema 17 add the central matchday opening flag and match-level deadline exceptions.
Existing and restored pre-17 matchdays start closed. Prior submission payloads, receipts, decisions and publication evidence remain unchanged. Management explicitly opens the intended matchdays after updating.

Lighthouse measures the main pages and some team and driver pages of the public website on phone and desktop, in every pull request that touches the website and after every publication. See [`docs/website-performance.md`](docs/website-performance.md).

CI distributes the complete test inventory across four core, three MariaDB and two browser groups, then enforces merged coverage and security checks through the required aggregate. See [CI test partitions](docs/ci-partitions.md).

Browser caches use the resolved Playwright/driver versions and platform identity. Docker installs and tests Chromium before copying the application JAR. See [Browser dependency caching](docs/browser-build-cache.md).

### Season rule documents

Open **All seasons → Edit → Rule documents** to enter optional Rulebook and Racing Etiquette URLs.
Both links belong to that season, including its archived public pages. Use absolute HTTPS URLs,
for example a published Google document or PDF. Leave a field blank to remove that link.
Community links are separate, see **Community links** in the admin.

Saving updates season configuration only. Use **Generate Site**, inspect the generated snapshot,
then explicitly publish through the existing publication workflow. Saving sends no Discord messages.
A URL does not freeze a document's contents: keep completed-season documents unchanged, or use a
stable published copy/PDF. V40 adds nullable document fields; backup schema 18 includes them and
schemas 1–17 restore missing links as empty.

Private Discord picks reuse their current private message as teams move through selections and submit forms. Discord still displays its privacy footer once on that message; exceptionally long summaries retain additional private chunks. Private Discord picks show deadlines and save times in the viewer's local timezone. Track search covers the available season pool and explains empty results. See the [Discord Integration wiki page](../../wiki/Discord-Integration#picks).

Season car pools can grow after picks have been submitted. Add categories or One-Makes to a frozen pool; existing entries and submissions stay unchanged. New entries must have eligible cars and cannot overlap existing frozen entries.

The generated season website includes an Incidents & rulings page with frozen incident reports and their last confirmed final ruling. Decided incidents that an admin recorded by hand appear there too, without their source link. Unapproved drafts, internal reasons, management/submitter IDs and Discord discussions are excluded. Corrections retain the last confirmed version until confirmed themselves. Publish through the existing Generate Site, preview and Pages approval workflow.

Isolated test installations can explicitly include Test-prefixed seasons with `CTC_SITE_INCLUDE_TEST_SEASONS=true`; production excludes them by default. This does not enable Pages publishing.

### Team signups

`CTC_SIGNUP_PUBLIC_BASE_URL` (`ctc.signup.public-base-url`) names the public address of this application below which the website reaches `/signup`; empty by default. `CTC_SIGNUP_DISCORD_INVITE_URL` (`ctc.signup.discord-invite-url`) is the invitation to the CTC Discord server, by default `https://discord.gg/Wh56Z8eg93`. The signup page of the website uses both; without the first one the page and its navigation link do not exist. Browsers may call `/signup` only from the origin of `CTC_SITE_PUBLIC_BASE_URL`. A client may send `ctc.signup.max-per-hour` signups per hour, 5 by default. The limits per client trust the proxies in `CTC_LIVE_TRUSTED_PROXIES`, as for the live page. When a flood fills the 200 places, choose the season on the Signups page and reject its open signups together. The [operator runbook](deploy/guides/operations.md#team-signups) lists the steps to open and close the signups; a deployment switches nothing on.

## Third-party sources

- Car and track catalog data and images come from the official [Gran Turismo website](https://www.gran-turismo.com).
- Track layout maps come from [GT-Engine](https://gt-engine.com/gt7/tracks/track-maps.html). The application downloads them at runtime into its upload directory; they are not part of this repository.
- Layout times of day and weather options follow the reviewed [GTPlanet reference](https://www.gtplanet.net/forum/threads/time-and-weather-settings-for-all-tracks-and-layouts-in-gran-turismo-7.420661/).
