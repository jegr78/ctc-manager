# Incidents recorded by hand

An admin records an incident of any race together with the stewards' ruling, without Discord. Past cases from 2024 to 2026 come in through a file. The Discord workflow with its windows, revisions and publications stays as it is.

## Data

V72 adds `recorded_incidents`: race, number, reporting team, location, involved drivers, description, analysis, decision, decision date, evidence links, source link and external reference. An incident with a decision is decided, one without is open; no state is stored.

## Decisions

| Question | Decision and reason |
| --- | --- |
| What is a match? | The playoff matchup of the race, else its match, else the race itself (`PairingKey`). Playoff races often have no match row. |
| Who keeps numbers unique per match? | `RecordedIncidentService` under the season lock. An admin or the import file can give a number from 1 to 9999; otherwise an incident takes the highest number of the match plus one, or the lowest free one once 9999 is taken. A number that another incident has is refused. The table stores only the race, so the database can only enforce one number per race. The data audit reports a repeated number. |
| What happens to numbers after a deletion? | They stay, because people may have quoted them. A free number is given again when an admin or a file names it, or when the deleted incident had the highest one. |
| Home and away | Not stored. Swapped sides change nothing in an incident. |
| Moving a match | Allowed, the incident follows its race. Its home and away sides may turn, by hand or with the seeds. Giving the race other teams is refused, because the reporting team and the drivers would no longer fit. |
| Deleting a race, match or matchday | Refused while it has recorded incidents, like penalties and reports. The foreign key has no cascade, so an unknown path fails instead of losing rows. |
| Results import | Keeps the race row of a recorded incident (`IncidentLifecycleGuard.keepsRow`). `protects` stays the question for the Discord report history, which also fixes the sides. |
| Involved drivers | A text snapshot, one driver per line, as "PSN ID · team". The form offers the PSN IDs used in the lineups of all races of the match and free text. The same drivers in another order count as unchanged. |
| Reporting team | A reference to one of the two teams that raced. |
| Required values | Race and description. Old cases often lack a location, a driver or a reporting team. |
| Long texts | `LONGTEXT` with 4,000 characters checked in the app. Three `VARCHAR(4000)` exceed the row size of MariaDB. |
| Line breaks | Stored as one line feed, before lengths are checked and values compared. Browsers send two characters. |
| Links | Evidence takes http and https, the source only https. Both are stored in ASCII and refused with credentials. |
| Two people edit one incident | The last save wins. There is no revision history. |
| Website | Decided incidents and Discord cases share one page, ordered by matchday, match name and number; Discord cases follow the numbers of their match. The source link and open incidents never leave the admin pages. |
| Correction of a public incident | Editing changes the next generated site. The approval of the site publication is the check. |

## Import

`/admin/import/incidents` takes a JSON file with up to 500 incidents and 1 MB. The preview maps each entry to season, matchday, match and race and lists every problem. "Import all" sends the same text again, maps it under the locks of all seasons and stores all entries in one transaction. If the result or a stored text differs from the preview, it shows the new preview and stores nothing. The preview shows race, track, start time, number, drivers, location and the beginning of the texts, because races without a start time are numbered by an order nobody can see in the file.

An entry is identified by `reference`, or by `sourceLink` when it has none. Capital letters do not count, because MariaDB compares the unique column that way. A known reference updates its incident, and the preview names the fields that change. Without a known reference, the entry takes the incident with its source link, if that one has no reference of its own. A source link that belongs to another reference is a problem. The optional `number` stays with the incident; two incidents can swap theirs in one file. Unknown fields are a problem, so a misspelled "decision" cannot turn a ruling into an open incident.

A season is found by its label in the season list, its public title or its name; a matchday by its label or, for playoffs, the name of the round; a team by its short name or name. `race` is needed when several races fit.

## Not included

Results, penalties, disqualifications, standings, statistics and Discord do not change. There is no public page per incident and no file upload.
