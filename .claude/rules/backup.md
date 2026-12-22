---
paths:
  - "src/main/java/org/ctc/backup/**"
  - "src/test/java/org/ctc/backup/**"
  - "**/*Backup*"
  - "**/*Restore*"
  - "**/*Archive*"
---

# Backup archives and restore

* **Regular match walkover backups:** Export `Match.walkoverTeam` as a UUID and eagerly fetch it in the backup graph. `MatchWalkoverReference` accepts nullable UUID text and the historical embedded team's ID only; never restore or retain its nested team data. All supported archive versions run bounded `MatchWalkoverBackupValidator` preflight for existing direct participants and `bye=false` before wipe. Preserve the nullable marker and original scores through `MatchRestorer`; no reaggregation. Share `MatchWalkoverRules` with writes and the read-only pairing audit. An unrelated ordinary walkover is valid; penalty history on a walkover remains prohibited.
* **Pool backups:** Since schema 16 the archive exports every entity table, including category entries, clauses, exact members, confidential pick history, private channel bindings and immutable publication attempts/snapshots. Schemas 1 through 6 may omit publication files; schema 7 requires them even when empty. Supported schemas 1 through 3 may omit the three pool files and default missing season fields to fixed/draft. Schema 4 requires those files even when empty. Validate pool ownership, clause types, nonempty/disjoint frozen snapshots, complete race selections and effective-home duplicate consumption before wiping data. Check IDs incrementally; pool preflight retains at most 100,000 compact reference rows and fails with DATA_MISMATCH at that limit. Legacy fixed-only rows are checked without retention. Restore saved membership without reevaluating car metadata. The read-only data audit reports pool inconsistencies without repairing snapshots. Keep `CAR_ELIGIBILITY` information separate from invalid provenance and pool integrity. Unknown category, drivetrain or model year explains which filters cannot match; unknown values remain valid, and the audit never fills them or changes frozen history.
* **Legacy backup fixtures:** When building an old-format fixture from a current export, explicitly remove window fields absent from its declared schema. Exercise non-default current window values before conversion so the fixture does not depend on earlier tests leaving defaults. Keep typed production import rejection and the negative schema cases unchanged.
* **Playoff leg labels:** An import runs `V56__DistinctPlayoffLegLabels.relabel` after the restore, because an older archive can hold playoff matchdays that share one label and would block the site generation.
