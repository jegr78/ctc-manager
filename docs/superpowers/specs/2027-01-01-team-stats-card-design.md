# Team stats card for /stats team

Status: approved by the owner on 2027-01-01, including the points marked "call".

## Intent

`/stats team` shows the stored Team Card, whose points and record say nothing about the figures of the answer: alltime
figures stand above a card with 0 points. The owner expects a card like the driver card, in the design of the season's
Team Card, with the stats on it. The owner also found a wrong best result: CLR was not 2nd in 2025.

## Goals

- `/stats team` shows a team stats card with the figures of the answer.
- No Discord request starts a browser.
- The best result is right on the card, in the text and on the website.

## Non-goals

- Any change to `/teamcard`, the Team Card or the driver card.
- An editor for the new template. Changes to the Team Card in the template editor do not reach the new card (call).

## Approaches

1. **Chosen by the owner:** the admin's "Generate" also stores a background without figures. A request writes the live
   figures onto it with Java 2D, as on the driver card. Every season needs "Generate All" once.
2. Draw everything on request with Java 2D. Nothing to generate, but gradients and the glow of the logo would only
   resemble the Team Card, and every design change would be made twice.

## The card

1080 x 1920 px. Left: CLR alltime. Right: ART in a season; its scored and conceded points and races are invented.

![Mockup of the team stats card](assets/2027-01-01-team-stats-card-mockup.png)

Text positions, sizes and the grid are those of `DriverCardPainter`. In the background: rails, frame, gradient, logo with
glow, CTC logo, "TEAM STATS", empty name bar in the team colour, boxes and labels. Drawn per request:

| Position | Content | Source in `TeamStats` |
|---|---|---|
| Top right, team colour | season title or "ALLTIME" | `period` |
| Upper left, large, team colour | RANK, "of N" below it | `rank`, `ranked` |
| Below it, white | POINTS | `matchPoints` |
| Name bar | team name, one line, black or white by the brightness of the bar | `name` |
| Below the bar, framed | short name | new field |
| Grid, row 1 | MATCHES, WIN RATE | `played`, `winRate()` |
| Grid, row 2 | WINS, LOSSES | `wins`, `losses` |
| Grid, row 3 | SCORED, CONCEDED | `pointsFor`, `pointsAgainst` |
| Grid, row 4 | DIFFERENCE, with "+" when positive; RACES | `difference()`, `races` |
| Bottom line, alltime | "4 seasons · 1 playoff · 1 title · best 3rd" | `seasons`, `playoffAppearances`, `titles`, `bestResult` |
| Bottom line, season | group, playoff result | `group`, `playoffResult` |

- The bottom line leaves out parts that are 0 or absent, and names draws only when there were any. The best result stands there
  without its season, which the text above names (call).
- The power rating is not on the card, because it does not belong to alltime figures. Top drivers stay in the text.
- Long text shrinks and is cut with "…" at the smallest size, as on the driver card.
- The painter reads the team colour from the background: the top of the rail for figures, the top of the bar for the
  contrast. So picture and figures match even after the team's colours were edited (call).

## The stored background

- "Generate" and "Generate All" on the Team Cards page store Team Card and background. Both are rendered before either file is
  replaced, each atomically. Cards that a Discord post or a match page generates write no background, so these do not take
  longer (call).
- File: `team-cards/<season>/stats/<file name of the card>`. The folder goes with the season's cards when a season is
  deleted. The ZIP download stays as it is.
- "Generate All" takes about twice as long, since every card needs two renderings.
- The Team Cards page names teams whose background is missing, so the owner sees which seasons need "Generate All" (call).
- Replacing a team deletes its background, because the successor can have the same file name. The page then asks for a new one.
- Backups hold neither cards nor backgrounds. After a restore both are generated again.

## Which background

- A season scope takes the team's background of that season only.
- Alltime takes the newest counted season with a background of the team whose figures are shown. Alltime figures of a sub-team
  are those of its parent, so that is the parent. This replaces the earlier rule that a chosen sub-team keeps its own card:
  CLR 2 must not stand above the figures of CLR (call).
- A parent without any background of its own, such as TNR, takes the newest one of its sub-teams, the first by name. Its own name
  and short name are drawn (call).
- As today, only teams that `teamsWithCard` lists count, and replaced teams do not.
- Without a usable background the answer is text, as today without a card. The old Team Card does not step in (call).
- The embed footer "Card of <date>" goes away for `/stats team`, because the figures are live. `/teamcard` keeps it.
- "Share in channel" draws the card again. The button IDs do not change. Limits and the 8 MB rule stay.

## Best result

Wrong today: in 2025 the bracket held only the final of the two group winners. `PlayoffPlaces.counted` gives teams outside the
bracket no place, so their rank in the combined table of both groups counts. CLR gets 2nd, a place a finalist holds. The career
page on the website shows the same.

New rule, once the title is decided, for a team in no bracket of the season:

- Every team of a bracket stands above it.
- With groups, teams with the same rank in their groups share a place. Without groups the order of the table counts.
- So its place is 1 + the teams in brackets + the teams outside them with a better rank.
- A team without a group in a season with groups goes by its rank in the whole table.
- A team whose placement matches are still open takes the free places behind the title bracket in the same way, so that it never
  shows the place of a finalist.

The owner gave the place of CLR, a shared 3rd. The places below follow from the same rule (call):

| Season 3, rank in the group | Teams | Place |
|---|---|---|
| 1st | P1Rx, P1R | 1 and 2, from the final |
| 2nd | CLR, AHR | 3 |
| 3rd | MRL, RA | 5 |
| 4th | BFS, ZFS | 7 |
| 5th | TCR, ART | 9 |
| 6th | GXR, DTR | 11 |

- Best results that change: CLR from "2nd in Season 3 - 2025" to "3rd (2×, latest Season 4 - 2026)", since CLR 1 also won the
  3rd place match in 2026. MRL from "5th in Season 1 - 2023" to "5th (2×, latest Season 3 - 2025)". GXR from 12th to 11th.
- VEZ was 11th in the table of 2026 but played in no bracket, while the other 13 teams hold a decided place, ART the 11th. VEZ
  changes from "11th in Season 4 - 2026" to 14th (owner).
- Seasons 1 and 2 stay as they are.
- The rank of a season in `/stats` and on the website remains the rank in its regular table.
- While the title is open, the regular rank counts as before.
- This is a fix of its own and lands before the card. The website shows it after the next site publication.

## Tests

- Best result: two groups with only a final, shared places, a bracket of four without groups, open title, replaced team, sub-teams.
- Background: both files or none, page reports missing ones, season deletion, a post writes none.
- Choice: parent, sub-team, parent without own background, older season, chosen season, missing file.
- Card: every field, longest name, light and dark team colour, draws, no group, no playoff.
- `PublicCardsRenderNothingTest` covers the new painter. The painter runs in the runtime image.

## Documentation

`.claude/rules/discord.md`, `.claude/rules/site.md`, `README.md`, `docs/operations/discord-integration.md` and the wiki. For
`/stats team` this design replaces the sections "Which Team Card" and "Answers" of `2026-12-31-discord-stats-cards-design.md`.
