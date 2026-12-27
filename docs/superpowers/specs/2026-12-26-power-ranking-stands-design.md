# Power rankings per stand

Approved by the owner on 2026-12-26. Changed on 2026-12-27: one final ranking at the end of the season replaces the stands of the playoff and placement rounds.

## Why

The page knew no point in time. It counted every season team (10 for 2023: a parent team and both sides of a replacement) and always hid the replaced MRL 2, although MRL 2 played the first matchday. The order was lost after the download, so a past season could not be documented.

## Goal

A season has a list of stands: Pre Season, every matchday of the regular season and every round of the playoffs and placement brackets, in playing order with the final last. The owner opens a stand, sorts the teams, saves, moves to the next stand and can return to every earlier one.

## Rules

* **Teams of a stand:** the teams that take part, without a parent whose sub-teams take part. A replaced team stays until the last stand with a match it played or that was due before its replacement, so pairings left over in the schedule do not count; Pre Season always shows the original team. Its successor appears after it. Playoffs keep all teams.
* **Order:** the saved order of the stand, else that of the nearest earlier saved stand, else the ratings. A successor takes the place of the team it replaced; other new teams follow by rating.
* **Ratings:** every stand has its own team ratings, which start with those of the nearest earlier saved stand. The Power Rankings are the only place to enter ratings; the season page shows the ones the teams start with. A team that joins later gets its starting rating at the stand before its first match. Added on the owner's request, so the rating of a team card matches its points and record.
* **Meaning of a matchday stand:** the state after the matchday. A graphic with figures from before the matchday (settings, lineups) takes the rating of the last stand played before it, never of a round played at the same time, one with figures including it (results) that of the matchday. The stored team card takes the latest rating.
* **Subtitle:** the name of the stand unless the owner enters another one.
* **Saving:** saving, downloading and preparing social media store the order.
* **Discord:** a matchday posts the order and subtitle of its stand.
* **racecast:** a race shows the kept graphic of its stand, else the nearest earlier one. Saving another order drops the kept graphics of that stand and of the unsaved ones that start with it. A graphic is kept only while it shows the saved rankings.

## Approaches

* **Stored per stand (chosen):** a new table and backup schema 34. Past stands stay available.
* **Not stored:** less work, but every stand starts at the rating again and Discord cannot post the owner's order.

## Out of scope

Rank changes between stands and rankings on the public site.

## Builder's calls

* One table with the teams as a list of IDs with their ratings. Teams that left the season are skipped when reading.
* The page works on one season instead of a year and number. Old links with `year` and `number` open the matching season.
