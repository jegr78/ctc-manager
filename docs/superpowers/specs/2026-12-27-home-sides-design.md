# Home and away sides

Date: 2026-12-27

Two rules decide who is at home in generated pairings. An admin can swap the sides of a match by hand at any time.

## Swiss rounds

For each pairing of a generated round, in this sequence:

1. The team with the lower balance of home minus away matches in the phase is at home.
2. With equal balances, the latest matchday counts on which one of the two teams was at home and the other away. The team that was away then is at home now.
3. Otherwise the better placed team is at home. In the first round the drawn order decides.

Walkovers count as scheduled matches. Byes and matches without an opponent do not count. A replaced team's matches count for its successor. The pairings themselves do not change.

A match counts once, by the sides of race 1. With several races that is the race that is not reversed against its match, because the match is created with the sides of race 1. The order of start times is not used: races without a start time have no reliable order. A single race counts by its own sides, which an import can have reversed.

`SwissHomeSides` holds the rule. `SwissPairingService` gives it the races it already loads for the played opponents. Rounds entered by hand keep the sides the admin chose, and they count in later rounds.

Replayed over the 56 pairings of a real season with 14 teams and 8 rounds, the rule gives 12 teams 4 home and 4 away matches, one team 5 and 3 and one team 3 and 5.

## Playoffs and placement brackets

The better seeded team, the one with the lower seed number, is at home in race 1, whichever bracket slot it holds. Further races alternate. Team 1 is at home when a seed is missing or both are equal.

`PlayoffSeed` stores one number per team and bracket. A team keeps it in every round and in the matches of beaten teams, so nothing has to travel with it.

`PlayoffHomeSides` holds the rule:

- The first race takes the side that is due. A race added beside others goes to the team with fewer home races, and with equal numbers continues the order of the stored races.
- When a team changes, all races turn if the side of race 1 is no longer the one that is due. The same happens when a saved seeding changes only the numbers.
- Races do not turn in a settled matchup (walkover, winner by hand, bye, not played), when a race of the matchup has results, when one of them was imported with its own match, or when an admin set the side by hand.
- New numbers can always be saved. A matchup that would turn but has picks, lineup submissions, incident records, live scoring, an unconfirmed post or a car or track conflict keeps its sides. The matchups are checked one after the other in bracket order, so two of them cannot give one team the same track twice. The message after the save names the turned matchups and those that keep their sides, with the reason.

Races that existed before this rule keep their sides until their teams or seeds change. No migration turns them, and the Data Audit does not report them.

## Swap by hand

Match pages and playoff matchup pages have a "Swap home and away" button. `HomeSideSwapService` turns every race of the pairing.

- Regular match: `homeTeam` and `awayTeam`, both scores and the teams of reversed races change places. The forfeiting team and the tie-break winner are stored as teams and stay.
- Playoff matchup: only the sides of the races turn. Slots, scores of the slots, winner and following matchups stay.
- An imported playoff match belongs to its matchup, so both pages swap both.

`playoff_matchups.manual_team2_home` (V70) stores the decision for a matchup: null leaves the side to the seeds, otherwise it says whether team 2 is at home in race 1. The stored races are not enough, because they lose their sides while a team is missing, and a matchup can be swapped before it has races. The decision belongs to the bracket slot, so it survives a change of teams. A swap back to the side of the seeds ends it. "Keep these sides" on the matchup page stores the current side as set by hand without turning anything, so that new numbers no longer matter. A regular match needs no column, because no rule touches a match that exists.

### When a swap is refused

- The match has a bye or one team is not known.
- Picks are open for the matchday of a race that is not finished. The home team can still pick or change its pick.
- A pick of the home team for a race that is not finished waits for its approval. A pick of the team that is away now does not block, because nobody can approve it before the swap back.
- A Discord post with the settings of a race is not confirmed yet.
- Live positions of a race without results changed within the last hour.
- The new home team already used the car, pool entry or track of a race at home and the season allows each only once, or the choice is no longer in the season pool. The existing checks of the race form decide this. A race with results swaps even if its car or track left the pool later, but once per season still counts.
- A swap back gives an unapproved pick its reservation again, and its car, pool entry or track is used elsewhere meanwhile. Without this check the database would hold a double choice that no backup import accepts.

Every refusal names the race and the team, and the car or track if one is the reason.

The form sends the team that the page showed at home in race 1. If another team is at home by then, nothing changes and the message says who is. A double click or an old page therefore never swaps back. The quick score form sends the home team of its labels, because it posts the points by side. The race form and the lobby settings import do the same with the home team they started from; choosing other teams in a current form still works.

Race 1 is the first race by start time, as in the labels, for pages, messages and this comparison.

Results, penalties, disqualifications, walkovers, decided matchups, lineup submissions and incident reports never stop a swap.

### Records that name home and away

Picks, publications, incident contexts, incident reports, penalty revisions and DSQ revisions store the sides of their time. They are evidence, so a swap does not rewrite them. Code that compares them with the race accepts the same two teams in the other order:

- Team penalties are read by the recorded team. The penalty page shows older corrections in the current order.
- An approved pick stays with the team that made it. The new home team does not see it and cannot pick for that race. An unapproved pick of a finished race no longer reserves car or track after a swap.
- A confirmed settings post keeps the setup public.
- Incident reporting goes on.
- The backup validators apply the same comparison.

Other writes still reject a real change of teams for races with such records.

Existing graphics, Discord posts and calendar events keep the old order until they are created again. The message after a swap says so. Discord channel names stay. Live scoring, the racecast feed and the public live page follow at once. In playoffs they show the home team of race 1 first in every race and in the total, like the graphics. Saved racecast references name the match or matchup and its races, not the sides, so they and a running event stay valid; the running event keeps its old title until racecast loads it again.

### Overwriting import

One rule: a stored race keeps its sides and its setup, and a scorecard never turns it. Only a race that the import creates takes its sides from the file.

- A single race is always reused, whichever team its scorecard lists first.
- Several races are assigned in race order: by start time, or without different start times with the race first that has the sides of its match. The sequence of home teams must equal the one of the scorecards. After a swap by hand the first scorecard names the other team, which looks exactly like scorecards uploaded in another order, so the import is rejected and says so. The way out is to swap the sides back, import and swap again, or to upload the scorecards in race order.
- Without such an order, for example three races without start times, races that hold nothing but results are replaced by as many races with the same home teams.
- Everything else is rejected and points to the race editor: another number of races, other home teams, or races with a track, car, settings, start time, calendar event or attachments that cannot be assigned.
- The first races of a matchup whose side was set by hand take that side. The scorecards then only decide how the races alternate.

## Backups

Schema 39 exports the new column. `HomeSideArchive` clears the field for older archives and requires it from schema 39 on.

`V68__PlayoffHomeRaces.align` runs only after an import of an archive before schema 38. An archive from schema 38 on comes from a database that V68 aligned already, and its sides are final: a single "Race 2" with team 1 at home is possible since schema 39, and V68 would turn it.

## Round-robin schedules

`MatchdayGeneratorService.balanceHomeAway` stays as it is. It compares the balances of the two teams too, but its tie goes to the team that comes first in the pairing, without looking at the last matchday. A replay for 3 to 16 teams over a full round robin ends with a difference of up to 4 between home and away matches, for example 3 with 14 teams, and with up to 7 matches in a row on the same side.
