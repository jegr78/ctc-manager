# Status of a race result

Approved by the owner on 2026-12-26.

## Why

Historic scorecards list drivers with 0 points. The editor requires a finishing position for everyone, so such a driver
either gets points he never had or loses his result. A disqualification can only be recorded after saving.

## Status

| Status | Position | Race points |
|---|---|---|
| Finished, the default | required | by position |
| DNF | required | by position, can be switched off (a disconnect keeps its points) |
| DSQ | required, with a reason | none, can be switched on |
| DNS | none | none |

* The editor preselects Finished, so a normal race needs no extra input.
* Drivers behind a DSQ without race points move up, as before. DNF, DNS and a DSQ with points move nobody.
* Pole and fastest lap points stay for DNF and DSQ. A DNS has neither.
* A DSQ entered in the editor writes the same permanent history as the disqualification page.
* Graphics, race page, live board and website show DNF, DNS or DSQ instead of a position.
* Statistics count a DNF as a race driven and a DNS not. None of the three counts for best or average position.
* The CSV position column also accepts `DNS` and a position with status such as `11 DNF`.
* Existing results stay unchanged. Backups carry the status; older archives import as Finished or DSQ.

## Approaches

* **Status on the result (chosen):** one source for points, display and statistics.
* No result row for a DNS: cannot be told apart from a forgotten entry, and the editor asks for it again.
* Only a "no points" switch: gives the right points but not the reason, which the owner wants to record.
