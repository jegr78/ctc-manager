# Video guides for /picks, /lineup and /incidents

Status: draft, waiting for the owner's approval.

## Intent

The 2027 season starts in March, and several teams are new to the league. Picks, lineups and incident
reports run through the CTC bot on Discord for the first time. The owner puts three short videos on the
CTC YouTube channel and links them in `#match-day-info`, so that every team and driver can look up at any
time how a command works, without asking the management.

## Goals

- One video each for `/picks`, `/lineup` and `/incidents`. Each one makes sense without the other two.
- A person who has never used the bot can carry out the command after watching.
- The picture resembles the Discord desktop client closely enough that a viewer recognises every menu,
  form and button.
- The videos show a believable season under the real 2027 rules.
- One command records and renders a video again after a dialog of the bot has changed.
- Readable on a phone and understandable without sound.

## Non-goals

- Admin pages. How management opens picks, approves them or publishes rulings is not shown.
- `/stats`, the team signup, the race itself.
- Real Discord, real teams, real drivers.
- Uploading to YouTube or posting in Discord. The owner does both.
- Running in CI. Recording is a maintainer run on the Mac.

## Anti-goals

- A dialog text, button or answer the real bot does not produce. Every bot message is what CTC sent. Only
  people's own chat messages are scripted.
- A recording that hides a failure: a step whose expected answer is missing stops the run.
- Any change of the existing `/view`, which racecast's matchday film uses by its test IDs.
- A clock that can be moved outside the `sim` profile.

## Approaches

The owner chose approach 3 on 2026-12-29.

1. **racecast's recorder and renderer.** Exists already, but spreads the guides over two repositories and
   records page video for long races, not small dialogs.
2. **Real Discord on the Playground server, by hand.** Looks exactly right. Every click is manual, with several
   accounts, and again after every change. Scripted user accounts are ruled out by Discord's terms.
3. **An own recorder in ctc-manager (chosen).** Guide, season and bot live in one repository and change together.
   Captions, zoom and rendering are built here, sized for short dialogs.

## The season

A synthetic season "CTC 2027" in the simulation instance, built for each run from an empty database.

| Setting | Value | Source |
|---|---|---|
| Lobby rules | profile CTC 2027 | season 2027, Rulebook 2.2 and 5 |
| Drivers per team | 6 | season 2027, Rulebook 2.1 |
| Race distance | laps, equal to 40 to 50 minutes | season 2027, Rulebook 2.1 |
| Car and track once per season for the home team | on | season 2027, Rulebook 3.1 and 3.3 |
| Car pool | the eleven categories and ten One-Makes of the season, with the same filters | season 2027, Rulebook 3.1 |
| Track pool | the catalog without dirt, snow, ovals and Nordschleife Tourist, as in the season | season 2027, Rulebook 3.3 |
| Matchdays | eight, on the published weekends, the first on 19 to 21 March 2027 | Rulebook 4 |
| Pick deadline | 14 days before the Friday of the planned weekend at 22:00 Berlin time, for matchday 1 Friday, 5 March 2027 | owner, Rulebook 2.3 |
| Lineup deadline | one hour before the start | CTC Manager |
| Reporting deadline | 24 hours after the planned start | Rulebook 10.1 |

- Eleven invented teams plus a community with two sub-teams, twelve places in one regular phase without groups, because
  the real format is open until the signup closes. They have full names, short names, colors and simple logos. Only
  matchday 1 gets pairings. The two teams of the filmed match have eight registered drivers each, the others six. No name,
  logo or PSN ID belongs to a real team or driver of the league. A check compares the invented names with a
  list the owner can extend; the real names are not committed.
- The Discord server is called "Community Team Cup" and has a believable channel list, among it `#match-day-info`,
  `#announcements`, `#results`, `#leaderboards`, the private team channel and the match channel. The bot is "CTC Manager App" with the
  CTC lightning logo as avatar and Discord's "APP" label, as on the real server.
- The filmed match is on matchday 1, Saturday 20 March 2027, 19:00 UK time. The bot shows it as 20:00 Berlin, and a caption says so. The home team submits a setup that
  keeps the rules: one category car, Racing tyres, a permitted track.
- Cars and tracks with their images come from the catalog seed that `sim/ctc-sim.sh seed-catalog` builds. The setup then applies
  the bundled track environment data on the GT7 Sync page; without it `/picks` asks for the time of day as free text.
- The pool definition is written down with the guide: the categories and their filters as on the season page of 2027, the
  One-Makes, and the 46 catalog layouts that season leaves out. The setup stops when a category matches no car.
- Server, roles, members and channels come from a guild file of the guides. racecast's film keeps the existing `guild.json`.
- Season, teams, drivers, matchdays and channel bindings are created through the admin pages or the documented imports,
  never by writing to the database. `/incidents` has no register button, so the setup registers it at the stand-in, as the
  operator does at Discord.

## The time

The dialogs show deadlines, and `/incidents` needs a time after the race and one after the deadline.
CTC reads the time of picks, lineups and incidents from one `Clock` bean. Under `sim` only, that bean
can be set through a route of the simulation controller. The recorder calls the stand-in, which passes the time on, because the
routes accept only the stand-in and loopback. The stand-in uses the same time for its message timestamps, and the recording
browser for relative times. The first call on a fresh instance may choose any time, so a guide can be recorded again after
March 2027. After that the clock only moves forward, and only while no dialog is open, because a jump expires open dialogs. Without a call it follows the real time, so the matchday simulation of racecast
does not change.

| Video | Time shown |
|---|---|
| `/picks` | Sunday, 28 February 2027, five days before the deadline |
| `/lineup` | Thursday, 18 March 2027 |
| `/incidents` | the evening after the race, then after the reporting deadline |

## The videos

English, 16:9, 1920×1080, about two to three minutes each. Large captions are part of the picture.
Every video has the same frame: a title card with the CTC look, "Who, where, until when" as one card, the steps, and a
closing card with the three things to remember and the link text "Questions? Ask in your team channel."
Captions use the words of the rulebook and one sentence each.

### /picks

1. Who, where, until when: every member of the private team channel, for home matches, until 14 days before the planned weekend.
   The bot shows the exact time.
2. Type `/picks`, choose the race, **Enter picks**.
3. Choose the track, then category or One-Make and the car. Caption: each entry and each track layout only once per season.
4. Fill in race values, race strategy, mandatory tyres and time, with start type and slipstream.
5. Choose the weather: **Preset**, with a short look at **Custom**.
6. Check the summary, **Confirm submission**. Caption: nothing is saved before this click.
7. Open `/picks` again: a team mate sees the saved picks and can replace them. The opponent does not see them.
8. Management reviews the picks. Approved picks are locked: `/picks` shows them without **Replace picks**. A change needs a return
   by management, and the bot then shows its reason. This needs the lock from the Rulebook in the bot (own pull request).
9. Management publishes the settings to both teams; the post appears in the match channel.

### /lineup

1. Who, where, until when: the private team channel, home and away matches, from the publication of the settings
   until one hour before the start.
2. Type `/lineup`, choose the race, **Enter lineup**.
3. Select five drivers.
4. The sixth is missing in the list: **New driver** with the PSN ID. With six selected the bot refuses another one.
5. **Review lineup**, then **Confirm lineup**. Caption: nothing is saved before this click.
6. Change it later: **Replace lineup**, swap one driver, confirm.
7. What happens with fewer than six drivers: the button reads **Confirm with 5 of 6 drivers**.

The button **Use this lineup for the next race** appears only for a match with several races. The regular season has one race per
match, so the video leaves it out.

### /incidents

1. Who, where, until when: the team manager or a nominated representative, in the match channel, until 24 hours after the planned start.
2. Type `/incidents`, **New report**, **Enter report**.
3. Choose the involved drivers of both teams, enter the replay timestamp, a description and a footage link.
4. Read the summary, **Confirm report**. The channel gets the neutral notice; the video shows the same channel as the opponent sees it.
5. **My reports**: **Edit report**, and where **Withdraw report** is.
6. After the deadline: the thread in the match channel with the reporting team, not the person. Two short scripted answers show that drivers and teams
   discuss and add footage there.
7. The ruling in the thread. The example is "forcing another driver off the track", 10 seconds, with the sentence that every
   penalty second also costs one team penalty point.

## How a recording works

1. **Start.** The command resets and starts the `ctc-sim` instance, imports the catalog seed and builds the season.
2. **Play.** A guide is a script of steps: who acts, what they do, which caption is shown, what must appear. Playwright
   plays it in the guide view, one browser context per person. Management actions happen between the steps, off camera.
3. **Capture.** The recorder takes sharp stills at double resolution after every visible change and stores the positions of
   the cursor and of the element in use. It does not film the page.
4. **Render.** A second step builds the video from the stills: cursor movement, click marks, typing, zoom to the dialog in
   use, captions, cards. Changing a caption or a duration needs only this step, unless the action itself changes.
5. **Result.** Per guide an MP4 (H.264), the chapter list for the YouTube description, a caption file (`.srt`), a title and
   description proposal and a thumbnail.

Stills instead of a page video keep small text sharp and make a run repeatable.

### Guide view

A second page of the stand-in, beside `/view`, with the same state and interaction routes. It reproduces the Discord desktop
client in dark mode: server bar, channel list with categories, message groups with avatar and time, bot label, "Only you can
see this", command list while typing `/`, select menus with search and check marks, forms as dialogs, threads and Discord's
timestamps, mentions and bold text. It uses no logo and no file of Discord; the videos do not claim to come from Discord.

### Command

`sim/guides/guide.sh record picks|lineup|incidents|all` plays and renders. `render <name>` repeats only the last step.
Results land outside the repository under `~/.ctc-sim/guides/`; stills of a replaced run are deleted. The command stops the
instance at the end and never touches the bot lab, the box or another Compose project. It refuses to start while another
session uses `ctc-sim`.

## Checks

- Unit tests for the caption timing, the chapter list and the script format, and for the guide view as for the existing one.
- An integration test that the moved clock changes the deadlines under `sim`, and a test that the route and the clock are missing in
  every other profile.
- The recording itself checks every step's expected answer.
- After rendering, a contact sheet with one still per caption, which I check before the owner sees the video.
- The owner approves each video by eye. `/lineup` comes first, because it is the shortest and shows the look of all three.

## Constraints

- The project rules apply: tests tagged by category, no new comment noise, README, wiki and `.claude/rules/discord.md` updated.
- New tools of the recorder stay out of the app image and out of the app's dependencies.
- The Mac is shared with other sessions: a run watches itself, stops at the first failure and cleans up.

## Left to the builder

- Language and libraries of the recorder; Python fits the existing `sim` tools.
- Exact invented names, setup values, caption wording and durations.
- Division into pull requests. A sensible order is clock, guide view, season, recorder with `/lineup`, then `/picks` and `/incidents`.
