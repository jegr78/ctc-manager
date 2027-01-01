# Cards for /stats and the new /teamcard

Status: approved by the owner on 2026-12-31, including the points marked "call". For `/stats team` the card of
`2027-01-01-team-stats-card-design.md` replaces the Team Card.

## Intent

`/stats` answers with text only. The owner wants a picture with it: the Team Card for a team, a CTC-branded card for a
driver. A new command `/teamcard` returns the current card of a team with rating and record. Spam and abuse must not
slow down the app.

## Goals

- `/stats team` shows a stored Team Card, `/stats driver` a driver card with the figures of the answer.
- `/teamcard` shows the newest stored card of a team.
- No Discord request ever renders a Team Card or starts a browser.

## Non-goals

- Automatic generation of Team Cards. The owner generates those of the active season after each matchday, once the
  ratings are updated, and those of archived seasons once with the existing "generate all" on the Team Cards page.
- A driver card in team colours, driver photos, comparisons, an admin editor for the driver card.

## Anti-goals

- A burst of requests that delays race graphics, picks, lineups or incidents.
- A card shown under the wrong team or without its season.

## Constraints

- The app container has 3 GB of memory, the Gateway two workers by default.
- Allowed mentions stay empty and names escaped. All texts are English.

## Approaches

1. Render cards on request with a cache. Always current, but needs a queue, a server-wide cap and strict limits.
2. Render ahead after each result. Requests stay cheap, but the app renders many cards nobody asks for.
3. **Chosen by the owner:** send the stored Team Card files, and use a fixed CTC picture for drivers.

The owner then asked which driver data goes where on the card. Reading (call): the CTC background is fixed, and name and
figures are written onto it. Java 2D does that without a browser. A trial in the JRE base image took about 165 ms per card.

## Which Team Card

| Request | Card |
|---|---|
| `/teamcard` | newest season with a stored card of the chosen team |
| `/stats team`, alltime | the same |
| `/stats team`, a season or the current one | that season only |

- Seasons are those `StatsSeasonService` counts, ordered by year and number.
- Only a team that `TeamCardService.teamsWithCard` lists for the season counts. A parent and its sub-team can share a
  short name and so a file name; this rule keeps a parent from showing its sub-team's card.
- Call: if the newest season has no stored card yet, the next older one is shown. The answer always names the season.
- Call: a chosen sub-team gets its own card, although its alltime figures roll up to the parent. A chosen parent gets the
  card of the newest season it raced in itself. A parent that only ever fielded sub-teams has no card.
- A team replaced during a season has no card for it, because its place belongs to the successor.
- Call: `/teamcard` suggests only teams that have a stored card.
- The figures in the text are live, those on the card are from its last generation. Between a result and the next
  generation they can differ. Call: the embed footer names the date of the card, "Card of 28 Dec 2026".
- Without a card `/stats` answers with text as today, and `/teamcard` says "No team card yet for <team>."
- The bot never calls `generateCard`, directly or through `DiscordPostService.ensureCardOnDisk`.

## Driver card

1080 x 1920 px like the Team Card, with its rails and frame in CTC yellow and white, PNG, about 960 KB. The owner chose the
format and a stylised racing driver with a helmet in the background, and confirmed the figures. Left in the mockup: a
season. Right: alltime with long values.

![Mockup of the driver card](assets/2026-12-31-driver-card-mockup.png)

| Position | Content | Source in `DriverStats` | If absent |
|---|---|---|---|
| Top left | CTC logo, "DRIVER STATS" | fixed | |
| Top right, yellow | season title or "ALLTIME" | `period` | |
| Upper left, large yellow | RANK, "of N" below it | `rank`, `ranked` | "-" |
| Below it, large white | POINTS | `points` | |
| Upper right | helmet, turned to the left, free of text | fixed | |
| Yellow name bar | PSN ID in black | `psnId` | |
| Below the bar, white | nickname (owner) | `nickname` | left out, also when it equals the PSN ID; the team moves up |
| Below that, grey | team of the season, alltime the last three and "+N" | `teams`, `moreTeams` | empty |
| Grid, row 1 | RACES, WINS | `races`, `wins` | 0 |
| Grid, row 2 | PODIUMS, POLES | `podiums`, `poles` | 0 |
| Grid, row 3 | FASTEST LAPS, BEST | `fastestLaps`, `bestPosition` | 0, "-" for BEST |
| Grid, row 4 | AVERAGE, PTS / RACE | `averagePosition`, `averagePoints` | "-" for AVERAGE |
| Bottom line, grey, centred | seasons (alltime), guest races, DSQs | `seasons`, `guestRaces`, `disqualifications` | parts that are 0 are left out |
| Behind name bar and grid | body of the driver, down to the lower edge | fixed | |

- The layout follows common sports cards (NBA 2K, Madden, Formula 1 stat cards): one large number top left, the figure turned
  and off centre with a free head, a name bar, the figures below it.
- The figures matter, the driver does not (owner). The grid lies over the body, with values more than three times the size of
  the labels.
- The driver is an own 3D model without a face or a brand. The helmet follows real ones: strip on the visor, visor mount with
  two screws, roof vents. Pose and mood follow the Gran Turismo Sport key visual the owner named: head slightly
  bowed, thin white lines, a chequered flag, hard light from behind. It must still read as a racing helmet at first glance
  (owner): light panels set off the dark visor, the chin protrudes, the back is round. None of its logos or brands is
  used, and the CTC colours stay. It carries the CTC logo on the side only, none on top (owner), and "COMMUNITY TEAM
  CUP" on the visor strip, centred and running from one side to the other, so that its beginning disappears around the
  curve (owner). A head and neck restraint sits behind the helmet and on the shoulders, with tethers and
  belts (owner). The figure stays in the background: black and grey, no yellow, over the whole height.
- The drafts are in `assets/driver-card/`: `helmet.html` draws `fig.png` with three.js 0.170.0 in a browser, `background.html`
  puts it on the card. Their README has the commands. They run only when the picture is drawn again, never in the app. three.js does not become a dependency.
- Background, driver, logo, boxes and labels are one PNG in the resources. Only the values are drawn. Its HTML source
  stays in the repository, with a documented command that draws the PNG again.
- The font is the bundled `ConthraxSb.ttf`. Long text shrinks to fit its box and is cut with "…" at the smallest size.
- If drawing fails, the answer goes out without the card. Characters the font lacks need no handling: PSN IDs and nicknames
  cannot contain any (owner), and it has every character of the 1531 names and titles on the published pages.
- Nothing is stored or cached.

## Answers

- Private as today. The text fields stay; the picture is the image of the embed, below them.
- `/teamcard name:<autocomplete>` has one option. Its embed shows the team name, linked to its season profile, the season
  title and the card. Rating, points and record are on the card, which is as current as its last generation.
- "Share in channel" posts the answer with its picture. It reads the file or draws the card again; if the file is gone,
  `/stats` shares text and `/teamcard` answers "No longer available".
- Share IDs stay stateless. The `/stats` ID names the chosen team instead of the parent, which gives the same figures and the
  same card without a new format. IDs of earlier buttons keep working. `/teamcard` uses `ctc-teamcard:share:<season team>`.

## Limits

- Call: one answer per member every 10 seconds, `/stats` and `/teamcard` together. Earlier requests get a private
  "Try again in N seconds." Autocomplete and the share button do not count, so an answer can be shared at once.
- After a failed lookup the next request waits two seconds, so that nobody holds the public worker with wrong names (owner,
  from the security review).
- One visible share per member and minute, now for both commands together.
- The check runs before a worker is taken. Only a delivered answer starts the ten seconds. A member has at most one
  request running, so that failed lookups cannot be used to flood the workers.
- Both commands use the existing `PublicWorkBudget`, so with two workers one stays free for picks, lineups and incidents.
- A picture above 8 MB is left out.

## Parts to change

- `PickGatewayMessage` gets an optional image with name and bytes. Private and visible sending in `JdaPickGatewayResponse`
  attach it. The simulation passes it to the stand-in, which shows it.
- `/teamcard` joins the commands of `PickGatewayDispatcher` and the routing in `PickGatewayConfiguration`. It runs with
  `app.discord.stats.enabled` and has its own registration button beside that of `/stats`.
- `TeamCardService.generateCard` replaces the file atomically, so that the bot never reads half a card.
- New: the lookup of the stored card, the driver card painter, and one member limit shared by both handlers.

## Left to the builder

Class names and packages, the exact sizes on the card within the mockup, and how the simulation carries the picture.

## Tests

- Card choice: sub-team, parent, shared short name, missing file, older season, chosen season.
- Limit: both commands together, expiry, busy requests, shares.
- Driver card: every field, longest names, no rank, only DSQs.
- No Discord path reaches `TeamCardRenderer`.
- Payload tests pin the command JSON and the real multipart form with the image, private and visible.
- The painter runs in the runtime image, not only on the build JDK.

## Documentation

`.claude/rules/discord.md`, `README.md`, `docs/operations/discord-integration.md` and the wiki. This design replaces the
"rendered image answers" exclusion of `2026-11-15-discord-stats-command-design.md`.
