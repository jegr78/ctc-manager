# Codebase review, 2026-09-29

Reviewed `master` at `b96fb531` with an initially clean working tree. No application code was changed. This report covers the current checkout, not a pull-request diff.

The main risk is inconsistent persisted state across workflows. Phase-aware reads coexist with older write paths, and several tests construct relationships that the corresponding production workflow never creates. Backup restoration also crosses a database/filesystem boundary that the deployed volume layout does not support.

32 findings: 13 P1 and 19 P2. The initial review contained 31 findings; F32 was confirmed while investigating the requested grilling decisions. P1 means a high-impact correctness, data-loss, or credential-exposure defect that should be addressed first. P2 means a narrower correctness or operational defect. These are review priorities, not CVSS scores. Findings describe reproducible conditions, not evidence that production has already suffered the failure.

## Scope and verification

| Area | Inspection |
| --- | --- |
| Domain | Entities, repositories, phases, scoring, standings, driver ranking, team succession, race and lineup changes, Swiss pairing, playoffs and seeding |
| HTTP and security | Controller/service boundaries, form DTOs, authentication profiles, template handling, upload paths and secret logging |
| Backup | Export, staging, validation, restore, locking, transaction events, audit and filesystem operations |
| Integrations | CSV/Sheets, driver matching, Calendar, GT7 scraping/sync, Discord clients, posting, channels and filters |
| Presentation | Public-site generators, graphics, relevant templates and browser rendering |
| Delivery | Maven lifecycle, coverage/static-analysis configuration, CI path filters, CodeQL gate, release and Docker/Compose |

The full lifecycle command `./mvnw clean verify -Pe2e` passed. Detailed results are recorded below. The MariaDB backup tests require `-Ddocker.available=true`, which was not supplied to this run; they must not be counted as verified merely because Docker is available. A separate temporary MariaDB bootstrap verified migration application and Hibernate schema validation, but does not substitute for those backup round-trip tests. Live Google/Discord/GT7 APIs, a deployed production instance, current dependency advisories, and a complete field-by-field migration/entity comparison are outside the verification performed here. This is a broad review, not a proof that every code path is defect-free.

Deliberately enabled OSIV, authentication only in `prod`/`docker`, and the runtime Playwright dependency are accepted project constraints. They are not findings. Existing migrations should remain immutable.

Supplemental probes ran against the compiled checkout and its actual dependencies, without changing repository tests:

* One overlapping Playoff RaceResult with 20 points produces 40 points and two starts in both phase and season ranking.
* A Swiss phase configured with two legs creates one race for a pairing. A walkover without results prevents the next round.
* 51 MiB expanded entries named `data/cars.json` or `junk.bin` pass `countUploadFiles`; identical content under `uploads/` is rejected at 50 MiB.
* A failing Spring AFTER_COMMIT listener logs an exception while its transaction caller still returns a success value.
* A template containing JavaScript passes the validator, and the actual Chromium renderer makes a request to a temporary loopback-only HTTP proof server.
* `A_B` and `A-B` produce the same site slug.
* The CodeQL gate exits successfully when a substituted API command fails.
* Renaming an anonymous Docker volume mount root in a disposable container fails with `Device or resource busy`. The container and anonymous volume were removed automatically.
* The actual application starts against a temporary MariaDB 11 database with the `local` profile, runs 18 successful migrations and passes Hibernate schema validation. The database container was removed after the check.

Probe sources live in `/tmp/CtcRankingReviewRepro.java`, `/tmp/CtcSwissReviewRepro.java`, `/tmp/BackupReviewProof.java`, `/tmp/CtcReviewProbe.java`, and `/tmp/CtcMariaDbReviewSmoke.java`. They are supplemental evidence, not committed regression tests. No external messages were sent and no production secrets were used.

## Findings requiring first attention

### F01, P1: Production Compose writes uploads and website output outside its volumes

Sources: [production profile](../../src/main/resources/application-prod.yml), [base configuration](../../src/main/resources/application.yml), [production Compose](../../docker-compose.prod.yml).

The production Compose selects `prod` and mounts `/app/uploads` and `/app/ctc-site-output`. Only the `docker` profile sets those output paths. The `prod` profile inherits `data/dev/uploads` and `docs/site`, so the documented production Compose writes into the container layer. Recreating the container loses uploads/custom templates and generated output. Automatic pre-import archives also lack a persistent volume.

Set production paths explicitly and persist recovery archives. Verify with a container recreation test that uploaded files, templates, generated output, and recovery archives survive. This finding applies to the checked-in Compose defaults; externally supplied path overrides can avoid it.

### F02, P1: Docker restore commits the database before an impossible upload-directory swap

Sources: [BackupImportPostCommitListener.java:89](../../src/main/java/org/ctc/backup/service/BackupImportPostCommitListener.java#L89), [docker-compose.yml](../../docker-compose.yml), [BackupController.java](../../src/main/java/org/ctc/backup/BackupController.java).

In the Docker profile, `/app/uploads` is a volume mount root. The AFTER_COMMIT listener renames that entire directory into `data/docker/import-backups/.../uploads-old` with `ATOMIC_MOVE`. A mounted directory cannot be renamed this way; the destination also belongs to another filesystem. The DB has already committed when this fails. Old uploads remain against the restored DB, and Spring's after-completion exception handling means the controller can still show import success. Its catch clause does not establish failure propagation.

Use a layout where the replaceable upload directory is inside a persistent volume, check swap prerequisites before DB mutation, and return the actual post-commit outcome. Add an integration test using the deployed mount layout and a controller assertion for filesystem failure. Existing tests use sibling directories under `@TempDir`; they miss the mount boundary. Both Spring exception handling and the mounted-directory rename failure were reproduced separately; a complete deployed backup import was not performed.

### F03, P1: Backup size limits do not cover data or unknown ZIP entries

Sources: [BackupArchiveService.java:385](../../src/main/java/org/ctc/backup/service/BackupArchiveService.java#L385), [BackupImportService.java:855](../../src/main/java/org/ctc/backup/service/BackupImportService.java#L855), [restore stream:699](../../src/main/java/org/ctc/backup/service/BackupImportService.java#L699).

Preview invokes the upload counter, which bounds `uploads/` only. Other entries are drained by ZIP traversal without those limits; restore reads data entries through an unbounded stream and builds each JSON object in memory. A tiny compressed archive can therefore exceed the advertised expanded-entry/total limits and consume excessive CPU or memory. The ZIP-bomb IT explicitly places its payload under `uploads/`, avoiding this gap.

Apply entry and cumulative expanded-size limits to every entry, including manifest/data/unknown entries, and enforce them again during restore. The 51 MiB supplemental probe confirms this bypass without exhausting memory.

### F04, P1: The actual CSV/Sheets import entry point has no encompassing transaction

Sources: [CsvImportService.java:123](../../src/main/java/org/ctc/dataimport/CsvImportService.java#L123), [CsvImportController.java:238](../../src/main/java/org/ctc/dataimport/CsvImportController.java#L238).

The controller calls `executeMultiRaceImport` directly. Only the different wrapper `executeImport` has `@Transactional`. Repository operations therefore commit separately on this path. A later failure can leave new entities behind or, with overwrite enabled, leave old races deleted. The controller's constraint-error message nevertheless promises rollback and says nothing was imported.

Put the transaction boundary on the invoked orchestration method and decide how accumulated row errors affect the commit. Add a real controller/service transaction IT that injects a failure after overwrite deletion and checks all prior data remains. Mockito-only service tests do not verify this behavior.

### F05, P1: Rejected race edits still commit changed entities

Source: [RaceService.java:181](../../src/main/java/org/ctc/domain/service/RaceService.java#L181), validation returns at lines 227–247.

`saveRace` changes managed Race, Match, and Settings before pool/reuse validation. Returning `SaveResult(false, ...)` ends the transaction normally, so dirty checking persists the supposedly rejected edits. Creating a rejected race can also leave a Match saved before validation.

Validate before mutation or use rollback-capable failure handling. A database IT must assert unchanged race/settings/match state after rejection, including absence of an orphan Match. Existing tests check the error result using mocks.

### F06, P1: Saving a return leg reverses its shared Match

Sources: [RaceService.java:183](../../src/main/java/org/ctc/domain/service/RaceService.java#L183), [RaceFormDataService.java:157](../../src/main/java/org/ctc/domain/service/RaceFormDataService.java#L157), [MatchService.java](../../src/main/java/org/ctc/domain/service/MatchService.java).

Even-numbered legs have reversed race-team overrides. The edit form displays those effective teams, and `saveRace` copies them onto the shared Match. Editing only leg 2's date can reverse leg 1, leave leg 2's overrides in place, and invalidate already stored score orientation. The same method creates a normal Match when editing a Playoff race that already belongs to a PlayoffMatchup.

Preserve the distinction between pairing teams and leg overrides, and between regular and playoff ownership. Test a two-leg match through edit/save and a real playoff race through the same controller path. The current edit fixture has no overrides.

### F07, P1: Playoff driver results count twice

Sources: [DriverRankingService.java:41](../../src/main/java/org/ctc/domain/service/DriverRankingService.java#L41), [PlayoffService.java:324](../../src/main/java/org/ctc/domain/service/PlayoffService.java#L324).

The phase ranking concatenates matchday-linked and playoff-linked result lists. Newly created playoff races satisfy both finders. Every overlapping result contributes points and starts twice, including season aggregation. A supplemental probe confirms 20 points become 40 and one start becomes two.

Merge by RaceResult identity or use one canonical query. Add an IT using `addRaceToMatchup`, not two disjoint mocked finder lists. Existing playoff ranking tests force the matchday finder to return empty.

### F08, P1: Team replacement updates succession but leaves phase rosters behind

Sources: [SeasonManagementService.java:432](../../src/main/java/org/ctc/domain/service/SeasonManagementService.java#L432), [StandingsService.java](../../src/main/java/org/ctc/domain/service/StandingsService.java).

Replacement adds/links SeasonTeam records but leaves PhaseTeam pointing at the predecessor. Standings initialize from PhaseTeam and resolve historical match IDs to the successor. If the successor lacks a PhaseTeam, its inherited results have no target standing and disappear. Generators reading PhaseTeam can continue pairing the predecessor.

Define phase/group succession behavior and update the affected rosters consistently. Add an integrated replacement → standings → pairing test. Existing replacement tests inspect SeasonTeam only; standings tests pre-install the successor roster independently.

### F09, P1: Destructive result changes leave stored team scores stale

Sources: [RaceService.java:313](../../src/main/java/org/ctc/domain/service/RaceService.java#L313), [DriverMergeService.java:137](../../src/main/java/org/ctc/domain/service/DriverMergeService.java#L137), [RaceLineupService.java:147](../../src/main/java/org/ctc/domain/service/RaceLineupService.java#L147).

Deleting a scored race does not recompute its Match or PlayoffMatchup aggregate. Merging drivers can delete a conflicting RaceResult without reaggregation. Changing a normal roster driver's fielding team also skips reaggregation because the lineup path triggers it only for selected guest changes. In each case the source results/lineups change while standings retain an earlier score.

Make every score-affecting mutation recompute from the surviving source data, including an empty result set. Verify deletion of the final leg, merge of two drivers with results in the same race, and a roster team change. Current tests assert deletion/counters, not stored aggregate consistency. Removing the last guest result was not separately proven and is not an additional finding here.

### F10, P1: Editing a Matchday moves it into REGULAR

Source: [MatchdayService.java:102](../../src/main/java/org/ctc/domain/service/MatchdayService.java#L102).

A label/sort edit always assigns `findRegularPhase(seasonId)`, including existing PLAYOFF or PLACEMENT matchdays. Their race results move into a different phase; a group from the previous phase can remain attached.

Preserve phase on ordinary edits, and require explicit validated handling for a phase move. Test edits in every phase and a grouped placement phase. Existing edit tests use REGULAR only.

### F11, P1: Versioned Discord webhook tokens reach logs unmasked

Sources: [logback-spring.xml:23](../../src/main/resources/logback-spring.xml#L23), [DiscordWebhookClient.java:67](../../src/main/java/org/ctc/discord/DiscordWebhookClient.java#L67), [DiscordConfigForm.java](../../src/main/java/org/ctc/discord/dto/DiscordConfigForm.java).

Configuration accepts `/api/v10/webhooks/...`, while console/file patterns mask only `/api/webhooks/...`. On an API error, the client logs the entire versioned URL, exposing its executable token to log readers. Current masking tests cover only the unversioned URL.

Avoid logging webhook secrets at the call site and cover all accepted URL formats in masking tests. Whether any configured token actually leaked requires a separate operational check; this review did not read production logs or tokens.

### F12, P1: A stripped backup can successfully erase data despite a populated preview

Sources: [BackupImportService.java:691](../../src/main/java/org/ctc/backup/service/BackupImportService.java#L691), [preview counts:865](../../src/main/java/org/ctc/backup/service/BackupImportService.java#L865).

Preview trusts manifest counts. After wiping tables, restore treats a missing data file as an empty table. A manifest-only archive can therefore empty the backed-up tables while preview reports claimed rows and execution succeeds. Removing just one file can do the same where dependent foreign keys do not prevent commit.

This behavior is explicitly accepted by a current stripped-archive test, so the contract needs a decision. Recommended contract: missing files are accepted only where a supported older schema explicitly allows them; announced data and actual row counts must agree before destructive changes. Test missing files with nonzero manifest counts and a manifest-only ZIP.

## Other correctness and operational findings

### F32, P1: Playoff corrections leave winners and progressed brackets inconsistent

Sources: [RaceService.java:262](../../src/main/java/org/ctc/domain/service/RaceService.java#L262), [ScoringService.java:171](../../src/main/java/org/ctc/domain/service/ScoringService.java#L171), [PlayoffService.java:186](../../src/main/java/org/ctc/domain/service/PlayoffService.java#L186), [manual winner:218](../../src/main/java/org/ctc/domain/service/PlayoffService.java#L218).

Changing or clearing race results recalculates playoff scores but neither revisits the declared winner nor coordinates subsequent participants. Winner determination and manual winner changes overwrite the immediate successor slot even if that next matchup already has races, results or its own winner. Its scores/results and later descendants remain unchanged. Hiding buttons after winner selection does not protect the POST service.

This was confirmed by following the score-edit and winner-setting call chains during grilling; no new runtime test was executed. Define rules for finalization and corrections after downstream play. At minimum, prevent a silent participant change in an already played successor and test both result correction and repeated winner selection across a progressed bracket. Ordinary score corrections that retain participants and an explicit bracket repair need distinct behavior.

| ID | Priority | Source | Trigger, effect, and recommended verification |
| --- | --- | --- | --- |
| F13 | P2 | [ImportLockedWriteRejector.java:67](../../src/main/java/org/ctc/backup/lock/ImportLockedWriteRejector.java#L67) | A writer passes `preHandle` before import acquires its lock, then commits during/after restore. Checking `isLocked()` once does not drain or coordinate existing writes. Use shared writer/exclusive-restore coordination; test a paused already-admitted POST. Current concurrency tests cover later imports, not in-flight writers. |
| F14 | P2 | [BackupImportService.java:468](../../src/main/java/org/ctc/backup/service/BackupImportService.java#L468) | Two sequential imports share a second-resolution backup directory. The second `CREATE_NEW` fails, then unconditional partial-file cleanup deletes the first import's valid recovery ZIP. Use collision-free directories and clean only files created by that invocation. Test two imports at the same timestamp. |
| F15 | P2 | [CsvImportService.java:139](../../src/main/java/org/ctc/dataimport/CsvImportService.java#L139) | Import into a PLAYOFF/PLACEMENT Matchday still uses REGULAR RaceScoring. Different phase points are persisted incorrectly. Resolve scoring from the validated target phase; test two distinct scoring schemes. |
| F16 | P2 | [CsvImportService.java:476](../../src/main/java/org/ctc/dataimport/CsvImportService.java#L476) | Team block order A/B in one scorecard and B/A in another creates two pairing keys and Matches, rather than legs of one pairing. Reversed reimports also miss duplicate detection. Normalize pairing identity while preserving leg orientation; test reversed blocks across previews. |
| F17 | P2 | [CsvImportService.java:453](../../src/main/java/org/ctc/dataimport/CsvImportService.java#L453), [playoff linking:219](../../src/main/java/org/ctc/dataimport/CsvImportService.java#L219) | Arbitrary existing Matchday/PlayoffMatchup IDs are accepted without season/pair validation. Driver/team lookup uses the submitted season while the race can attach elsewhere. Reject contradictory metadata before writes; test cross-season IDs and wrong playoff teams. |
| F18 | P2 | [StandingsService.java:258](../../src/main/java/org/ctc/domain/service/StandingsService.java#L258) | Alltime loops all phases but ordinary standings read only Matches. Real PlayoffMatchups never contribute despite the documented all-phase contract. Choose the bracket contribution rule, then test real playoff creation and scoring. The current “includes playoff points” test constructs a normal Match in PLAYOFF. |
| F19 | P2 | [StandingsService.java:309](../../src/main/java/org/ctc/domain/service/StandingsService.java#L309) | Buchholz uses phase points but season-wide opponents. REGULAR/PLACEMENT with overlapping teams can change each other's tiebreak ranking. Scope opponents to the requested phase/group; test isolated rankings before/after another phase's matches. |
| F20 | P2 | [SwissPairingService.java:52](../../src/main/java/org/ctc/domain/service/SwissPairingService.java#L52), [completion:140](../../src/main/java/org/ctc/domain/service/SwissPairingService.java#L140) | A valid walkover has null numeric scores and no driver results, so Swiss considers it incomplete and blocks the next round. Use the same completion rule as standings; add a walkover transition test. Supplemental probe confirms the block. |
| F21 | P2 | [SwissPairingService.java:267](../../src/main/java/org/ctc/domain/service/SwissPairingService.java#L267) | Swiss ignores configurable `phase.legs` and creates one Race per pairing. Either honor configured legs or reject unsupported configurations explicitly. Probe confirms `legs=2` still creates one race. |
| F22 | P2 | [SeasonManagementService.java:342](../../src/main/java/org/ctc/domain/service/SeasonManagementService.java#L342) | Removing Team A is blocked by any PhaseTeam for Team B in the season, even after A leaves all phases. Query the selected team; test one removable team while another remains rostered. |
| F23 | P2 | [PlayoffSeedingService.java:85](../../src/main/java/org/ctc/domain/service/PlayoffSeedingService.java#L85) | Empty selections are skipped, so a previously selected team cannot be cleared and all-empty submission retains old seed numbers. Define clear semantics and test select → clear → reload. Current null-selection test enshrines skipping rather than checking the UI contract. |
| F24 | P2 | [DiscordPostController.java:78](../../src/main/java/org/ctc/discord/web/DiscordPostController.java#L78), [DiscordPostRef.java](../../src/main/java/org/ctc/discord/dto/DiscordPostRef.java) | Season filter reads only `seasonId`, but actual match/day/race refs set only their own IDs. Most real posts disappear under a season filter. Resolve season consistently; test posts created through real reference mapping. Current filter fixture sets both IDs artificially. |
| F25 | P2 | [DiscordChannelService.java:68](../../src/main/java/org/ctc/discord/service/DiscordChannelService.java#L68) | A repeated create POST for an already linked Match creates a second channel/webhook and overwrites stored IDs. Old channels/posts remain. Make creation idempotent or reject linked matches; test repeated and concurrent requests. |
| F26 | P2 | [TemplatePreviewService.java:365](../../src/main/java/org/ctc/admin/service/TemplatePreviewService.java#L365), [AbstractGraphicService.java:41](../../src/main/java/org/ctc/admin/service/AbstractGraphicService.java#L41), [OverlayGraphicService.java:120](../../src/main/java/org/ctc/admin/service/OverlayGraphicService.java#L120) | The expression blocklist accepts arbitrary HTML scripts/resource URLs. Unsandboxed server-side Chromium executes them and can reach loopback addresses; the sandboxed preview iframe does not protect PNG rendering. Overlay team names also enter `th:utext` without HTML escaping. Decide whether templates are trusted executable input; otherwise escape text, disable scripting and restrict renderer requests. The loopback request was reproduced. This is an authenticated-admin boundary, not a demonstrated unauthenticated exploit or JVM RCE. |
| F27 | P2 | [SiteSlugger.java:9](../../src/main/java/org/ctc/sitegen/SiteSlugger.java#L9), [DriverProfilePageGenerator.java:166](../../src/main/java/org/ctc/sitegen/DriverProfilePageGenerator.java#L166) | Distinct valid names such as `A_B` and `A-B` share one output filename. Later writes replace the earlier profile, and both links point to one page. Preflight collisions or allocate stable unique slugs while preserving existing URLs. Test two colliding teams/drivers. Slug collision was reproduced. |
| F28 | P2 | [SiteGeneratorService.java:72](../../src/main/java/org/ctc/sitegen/SiteGeneratorService.java#L72) | Generation deletes the prior output before querying/rendering. Any later I/O/template/data failure leaves an incomplete site; concurrent calls also delete each other's output. Generate in a temporary sibling, validate, then publish under coordination. Test mid-generation failure and concurrent requests with a previously valid site. This affects generated artifacts; it does not itself replace an already deployed Pages site. |
| F29 | P2 | [ci.yml:34](../../.github/workflows/ci.yml#L34) | The changed-path gate omits `scripts/**`, although Maven invokes guards there. A guard-only change gets successful CI jobs without build/tests or Docker validation. Include executable build inputs; test changed-path classification for a guard-only diff. |
| F30 | P2 | [codeql.yml:88](../../.github/workflows/codeql.yml#L88) | Alert retrieval suppresses stderr and converts API errors into empty success. Alert identity is only rule plus file, hiding additional alerts of the same rule in a previously affected file. On master pushes, head/base are also both master. Fail on retrieval errors and compare actual alert/analysis identities against a valid base. The API-failure probe returns exit 0 with “No HIGH/CRITICAL alerts”. |
| F31 | P2 | [release.yml:131](../../.github/workflows/release.yml#L131) | Release runs independently of CI, invokes `verify` without the E2E profile, and has no concurrency control. A commit can publish despite E2E/CodeQL failure; overlapping pushes can race version/tag/snapshot operations. Require successful checks for the released commit and serialize release mutations. Test failed-gate and overlapping-run behavior before publishing. |

For F30, the repository-alert API supports both `ref` and `pr`; the `pr` parameter is not a finding. This was checked against [GitHub's code-scanning REST documentation](https://docs.github.com/en/rest/code-scanning/code-scanning#list-code-scanning-alerts-for-a-repository). The defect is the local failure/identity handling, not the presence of that supported parameter. The CodeQL query filters also exclude SSRF/ZIP-slip/path-injection rules globally, so their existing accepted-site documentation should not be mistaken for continued coverage of future sites using those rules.

## Test strategy implied by these findings

Keep the broad suite and add transition tests with real DB relationships where mocks currently hide the failure. Highest-value cases are failed race edit, actual multi-race import rollback, team replacement followed by standings/pairing, real playoff creation followed by ranking/alltime, and score-affecting deletion/merge/lineup updates. Backup tests need mounted-volume boundaries, incomplete archive checks, and an already-running writer.

Do not increase coverage thresholds or add assertions that merely repeat implementation decisions. Tests should assert user-visible state and the consistency of source data and aggregates. Current coverage excludes several Playwright graphics services by design, so its percentage cannot establish renderer safety.

## Decision tree for the grilling session

The initial independent decisions are remediation scope, backup acceptance/recovery contract, alltime playoff semantics, template trust, URL-collision policy, and release gating. Their answers unlock more specific decisions about migrations/recovery layout, reaggregation, phase succession, pairing orientation, browser resource policy, URL aliases, and release retry behavior. No fixes are authorized by this report alone. Implementation follows only after shared understanding is confirmed, as required by the invoked grilling skill.

### Accepted recommendations, rounds 1 and 2

The user accepted each round with “passt, weiter”. Implementation has not started.

| Question | Settled decision |
| --- | --- |
| Q1 | Plan all twelve P1 findings, starting with restore/data loss, followed by scoring consistency and token protection. |
| Q2 | Validate required backup files and announced counts before destructive changes; permit omissions only for explicitly supported older schemas. |
| Q3 | Include all phases in Alltime standings; concrete playoff contribution remains open. |
| Q4 | Graphics templates are presentation input: disable JavaScript, control resources, escape text. |
| Q5 | Preserve existing public URLs; allocate distinct stable URLs for new collisions. |
| Q6 | Keep automatic releases, require successful checks for the released commit, and serialize release operations. |
| Q7 | Restore success requires both database and uploads; preflight conditions, retain recovery data, and expose partial failures with a recovery path. |
| Q8 | Block new writers, wait a bounded period for admitted writers, abort import before mutation on timeout. |
| Q9 | Reject the entire invalid scorecard import without changes and show all detected errors. |
| Q10 | Block ordinary edits to pairing, phase, or leg orientation after scoring. Allowed edits preserve pairing; result/lineup corrections fully reaggregate. |
| Q11 | Successor inherits all predecessor phase/group places and prior standings points, including completed phases; keep original race/driver history. |
| Q12 | Graphics may use supplied/uploaded assets only; the renderer has no network access. |
| Q13 | Finish an active release; combine waiting changes into the latest fully checked revision and skip obsolete queued revisions. |
| Q14 | Audit existing data after repairs without initial writes; recompute unambiguous values later and resolve ambiguous relationships individually. |

### Accepted recommendations, round 3

| Question | Settled decision |
| --- | --- |
| Q15 | Count one complete playoff matchup as one Alltime game, not each leg. |
| Q16 | Award Alltime match points from the corresponding phase's MatchScoring. |
| Q17 | Preserve the existing winner basis of summed race points across legs. |
| Q18 | Swiss honors configured leg counts and home/away orientation. |
| Q19 | Retain the previous generated site if generation fails; publish only a complete validated output. |
| Q20 | Reject replacement when the successor already holds a place in an affected phase; exclude succession cycles. |
| Q21 | Freeze all playoff seeding once any matchup has results or a declared winner; before start, allow full editing and clearing. |

### Accepted recommendations, round 4

| Question | Settled decision |
| --- | --- |
| Q22 | Include a playoff matchup in Alltime only after explicit completion with a declared winner. |
| Q23 | A declared official winner controls Alltime win/loss and match points, including manually resolved race-point ties. Preserve actual race points. |
| Q24 | Sum actual race points from all legs without normalizing different leg counts. |
| Q25 | Require explicit reopening for changes to a decided playoff matchup; mark it for a new decision and inspect bracket consequences. Never silently change winner or successor participants. |

### Accepted recommendations, round 5

| Question | Settled decision |
| --- | --- |
| Q26 | Explicitly identify playoff byes; use the regular bye contract: one win/game, phase win points, and 0:0 race points. |
| Q27 | Explicitly identify playoff walkovers; use the existing regular walkover formula, including synthetic race points and zero loser match points. Do not multiply it by leg count. This is an explicit exception to Q24. |
| Q28 | Normal winner selection requires completion of all scheduled legs; early completion requires an explicit reasoned administrative decision. |
| Q29 | Block ordinary reopening when any dependent descendant has results or a declared winner. Such cases require a separately reviewed bracket correction; never delete or reattribute descendant results automatically. |
| Q30 | A winner contrary to race scores is allowed only as a reasoned official rule decision, such as disqualification. Record the decision and preserve original race points. |

### Accepted recommendation, round 6

| Question | Settled decision |
| --- | --- |
| Q31 | For an allowed reopening, retain descendant schedules/general settings, remove obsolete advancement, and review or recreate participant-dependent lineups, car/track selections and graphics before reuse. Preserve previous values in change history. |

All identified product-policy branches have now been visited. The question frontier is empty; final confirmation of shared understanding is pending. No implementation, historical-data correction, commit, issue creation or release has been performed. The original request is review plus grilling; accepting these decisions alone does not start a repair project.

### Coverage of findings by the agreed contract

| Findings | Governing decisions and required behavior |
| --- | --- |
| F01, F02, F03, F12, F13, F14 | Q2, Q7, Q8: persistent storage/recovery layout, full archive validation before destruction, correct post-commit outcome, writer coordination, collision-free recovery backups. |
| F04, F15, F16, F17 | Q9, Q10: atomic import, target-phase scoring, one pairing identity across reversed team blocks, preserved leg orientation, and validation of season/phase/pairing relationships. |
| F05, F06, F09, F10 | Q10, Q14: rejected edits leave no mutations, allowed edits preserve structure, every score-affecting change reaggregates, historical anomalies are audited before correction. |
| F07, F18, F19 | Q3, Q15–Q17, Q22–Q24, Q26–Q28, Q30: count each result once, isolate phase opponents, and use the explicitly agreed Alltime/finalization/special-outcome rules. |
| F08, F22 | Q11, Q20: complete phase/group succession, guard the selected team's membership, reject roster collisions and cycles, retain original history. |
| F20, F21 | Q18, Q26, Q27: respect configured Swiss legs and treat legitimate byes/walkovers as completed outcomes. |
| F23, F32 | Q21, Q25, Q28–Q31: editable/clearable pre-start seeds, frozen started seeding, explicit finalization/reopening and protection of progressed descendants. |
| F11, F24, F25 | Q1 and the existing feature contracts: do not log webhook tokens, return real posts for their actual season, and prevent duplicate channel creation. No external token rotation or channel cleanup has been executed or authorized by this review. |
| F26 | Q4, Q12: presentation-only templates, escaped text and no renderer network access. |
| F27, F28 | Q5, Q19: stable distinct URLs without breaking existing ones; publish only a complete validated site and preserve the prior output on failure. |
| F29, F30, F31 | Q6, Q13: include executable guard inputs in CI, fail on alert retrieval errors and compare actual alerts, gate and serialize releases, coalesce obsolete waiting revisions. |

Implementation details that do not change these behaviors remain engineering choices. Verification should exercise actual service/controller transitions, DB relationships and volume boundaries, not mock fixtures that assume the required postconditions.

The remediation order is storage/archive/restore/import integrity first, then editing/scoring/succession and credential protection. F32 extends the initial P1 scope to 13 findings. The remaining 19 P2 findings follow with the same agreed invariants. Any discovered historical corruption first produces a read-only report; ambiguous reconstruction requires individual decisions.

## Final verification result

`./mvnw clean verify -Pe2e`: **BUILD SUCCESS**, 7 minutes 41 seconds, completed at 22:14 Europe/Berlin on 2026-09-29.

| Reports | Tests reported | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| Surefire | 1,851 | 0 | 0 | 3 |
| Failsafe, integration plus E2E | 680 | 0 | 0 | 2 |
| Total | 2,531 | 0 | 0 | 5 |

The E2E execution reported 116 tests. Skips comprise two manual graphics-preview tests, one disabled SeasonPhase controller test awaiting fixture rework, and the two conditional MariaDB backup suites. Nested conditional skips follow the counts emitted by the Maven XML reports; this table does not claim that every disabled nested method executed.

JaCoCo reports 10,115 covered and 1,141 missed lines, **89.86%** within its configured scope, above the 82% gate. Checkstyle, template/assumption/retry guards, SpotBugs and the find-sec-bugs loading guard passed. The remote CodeQL workflow was inspected and its shell failure behavior probed, not run as a local CodeQL scan.

Supplemental Docker mount check and MariaDB application bootstrap passed their expected assertions. Full build log: `/tmp/ctc-full-review-build.log`. MariaDB bootstrap log: `/tmp/ctc-review-mariadb-smoke.log`. Git remained on `master` at `b96fb531`; the only repository addition is this review document.
