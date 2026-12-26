# Power rankings per stand

Approved by the owner on 2026-12-26.

## Why

The page knew no point in time. It counted every season team (10 for 2023: a parent team and both sides of a replacement) and always hid the replaced MRL 2, although MRL 2 played the first matchday. The order was lost after the download, so a past season could not be documented.

## Goal

A season has a list of stands: Pre Season, every matchday of the regular season and every round of the playoffs and placement brackets. The owner opens a stand, sorts the teams, saves, moves to the next stand and can return to every earlier one.

## Rules

* **Teams of a stand:** the teams that take part, without a parent whose sub-teams take part. A replaced team stays until the last stand with a match of its own; Pre Season always shows the original team. Its successor appears after it. Playoffs keep all teams.
* **Order:** the saved order of the stand, else that of the nearest earlier saved stand, else the rating. A successor takes the place of the team it replaced; other new teams follow by rating.
* **Subtitle:** the name of the stand unless the owner enters another one.
* **Saving:** saving, downloading and preparing social media store the order.
* **Discord:** a matchday posts the order and subtitle of its stand.
* **racecast:** a race shows the kept graphic of its stand, else the nearest earlier one. Saving another order drops the kept graphic of that stand.

## Approaches

* **Stored per stand (chosen):** a new table and backup schema 34. Past stands stay available.
* **Not stored:** less work, but every stand starts at the rating again and Discord cannot post the owner's order.

## Out of scope

Rank changes between stands and rankings on the public site.

## Builder's calls

* One table with the order as a list of team IDs. Teams that left the season are skipped when reading.
* The page works on one season instead of a year and number. Old links with `year` and `number` open the matching season.
