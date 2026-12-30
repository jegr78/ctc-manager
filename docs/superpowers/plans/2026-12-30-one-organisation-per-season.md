# One Organisation per Season Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A driver who raced for one organisation in a season can never be stored for another one, except as an explicit guest.

**Architecture:** `DriverOrganisationRule` answers which organisation a driver's results bind him to. Every write path calls it before it stores anything. Registrations move only through `DriverTransferService` with an explicit confirmation.

**Tech Stack:** Java 25, Spring Boot 4, JPA on H2 and MariaDB, Thymeleaf, JUnit, Playwright.

**Spec:** `docs/superpowers/specs/2026-12-30-lineup-driver-search-design.md`, sections "One organisation per season", "Moving a registration" and "Registration on apply". The dialog is in `2026-12-30-lineup-driver-search.md`, which builds on this plan.

## Global Constraints

- Nobody can override the rule, management included. No override flag, parameter or setting.
- No new path makes a driver a guest or moves his registration by itself. Every new checkbox starts unchecked.
- Sub-teams of one community are one organisation. A replaced team and its successors count as one.
- Only non-guest results bind. DNS does not bind.
- A write is refused only when it adds a second organisation. Seasons that already break the rule accept unrelated edits.
- Imports keep their behaviour and controls, automatic guest starts of the result import included. They only never store a breach of the rule.
- No migration and no new backup schema. Restores never run the rule.
- Every checked path holds the season lock (`ScoreWriteLockService` or `findByIdForUpdate`) before it reads results.
- Repository `CLAUDE.md` applies: TDD, Given-When-Then names, `@Tag("integration")` on ITs, no comment pollution.

## Review Focus

- Correcting a wrong team in the driver's only race: allowed, because no other race binds him.
- Results of two races for different organisations saved at the same time: the second waits for the lock and is refused.
- A form opened before the registration changed: the move is refused, nothing is stored.
- A result without a lineup row: the registration names its team, so it binds too.
- A guest row turned into a roster row: checked like a new row.

---

### Task 1: The rule

**Files:** Create `domain/service/DriverOrganisationRule.java`. Test `DriverOrganisationRuleIT`.

**Interfaces:**
- Produces:
  - `List<Team> boundTeams(Season season, UUID driverId, UUID exceptRaceId)`: one team per organisation the driver has a non-guest, non-DNS result for. The lineup row names the team, else the registration. `exceptRaceId` may be null.
  - `void require(Season season, Driver driver, Team team, UUID exceptRaceId)`: passes when `boundTeams` is empty or holds a team of the same entrant. Otherwise throws `BusinessRuleException`: `<PSN ID> already raced for <short name> this season and cannot race for another team`.
  - `void requireInAdmin(...)`, same parameters: the same message plus `. The only option is a guest start in the race lineup`.
  - `boolean sameEntrant(Season season, Team first, Team second)`: `LineupTargetRules.sameOrganisation` of the teams or of their `Season.activeTeam`.
  - `List<Race> openStarts(Season season, UUID driverId, Team team)`: races without results that hold a non-guest row of the driver for the same entrant.
  - `List<Violation> violations(Season season)`; `record Violation(Driver driver, List<Team> teams)`.

- [ ] Tests: no result; own organisation; sister sub-team; replaced team and successor; other organisation refused with both exact messages; guest result; DNS; result without row bound through the registration; `exceptRaceId` leaves out that race; a driver who already has two organisations passes for either and is refused for a third. Run `./scripts/test-feedback.py integration DriverOrganisationRuleIT --unit LineupTargetRulesTest`, expect a compile failure.
- [ ] Implement with the season-wide repository finders. Run, expect pass, commit `feat(scoring): add the one organisation per season rule`.

### Task 2: Moves need a confirmation

**Files:** Modify `DriverTransferService`, `DriverService.assignToSeason`, `DriverController`, `driver-form.html`. Test `DriverRegistrationMoveIT`, `DriverServiceTest`, `DriverControllerTest`; adapt `ScoredRosterChangeIT`, `DriverTransferPagesIT`, `ScoreConcurrencyIT`.

**Interfaces:**
- Consumes: Task 1.
- Produces: `DriverTransferService.transfer(SeasonDriver registration, Team team, boolean confirmed): int`; `DriverService.assignToSeason(UUID driverId, UUID seasonId, UUID teamId, boolean moveConfirmed): String`.

- [ ] Tests: a move inside the organisation needs no confirmation and keeps today's attribution rows; to another organisation without confirmation it is refused with `Confirm that <PSN ID> moves from <old> to <new>`; with confirmation it moves; with a result it is refused even when confirmed; with an open start it is refused and names the matchday: `<PSN ID> is in the lineup of <old> for <matchday>. Take him out there first`; a new registration for an organisation he is not bound to is refused. Run, expect failures.
- [ ] Implement. Check after the season lock and `refresh`. The form gets the unchecked checkbox `moveConfirmed`: `Move the driver if he is registered for another organisation. Both teams and the driver agreed.`
- [ ] Existing tests that move a scored driver to an opponent use a sister sub-team instead where they prove attribution. Where the point was the cross-organisation move, they assert the refusal. Keep every total they check.
- [ ] Run, expect pass, commit `feat(drivers): move a registration only when confirmed`.

### Task 3: Lineup editor and results

**Files:** Modify `RaceLineupService.saveLineup`, `RaceService.saveResults`. Test `OneOrganisationWritesIT`; adapt `RaceLineupServiceTest`.

**Interfaces:** Consumes `requireInAdmin`.

- [ ] Tests for the editor: a roster row for a second organisation is refused and no row changes; the same driver as a guest is saved; a guest changed to roster is refused; correcting the team in his only race is saved; saving unchanged rows of a season that breaks the rule succeeds.
- [ ] Tests for results: a new result whose row or registration names a second organisation is refused and nothing is stored; a guest row passes; DNS passes; DNS changed to a finish is checked; an unrelated correction in a season that breaks the rule succeeds; two results saved at the same time in two races leave exactly one. Run, expect failures.
- [ ] Implement. The editor checks roster rows that are new or differ from the stored row. The results check drivers whose result is new or was DNS. Both pass the current race as `exceptRaceId` and check before the first write.
- [ ] Run, expect pass, commit `feat(scoring): refuse a second organisation in lineups and results`.

### Task 4: Apply a lineup

**Files:** Modify `LineupApplyService`, `LineupSubmissionService`, `LineupApplyForm`, `MatchdayLineupAdminService`, `matchday-lineup-detail.html`. Test `LineupSubmissionIT`, `MatchdayLineupControllerIT`.

**Interfaces:**
- Produces: `LineupApplyService.apply(UUID submissionId, long expectedVersion, int revisionNumber, Map<String, UUID> links, Set<UUID> moves, boolean resultsConsent, ManagementPickActor actor): List<String>`; `LineupApplyForm.moves: Set<UUID>`; `MatchdayLineupAdminService.Detail.moves: List<Move>` with `Move(UUID driverId, String label)`.

- [ ] Tests: a linked existing driver without registration is registered; every new registration names the main team while the row names the sub-team; an existing registration in the organisation stays; a driver registered elsewhere without `moves` is refused, and rows, drivers and registrations stay unchanged; with `moves` he moves and the message names the move; `moves` naming a driver who needs none changes nothing; a bound driver is refused even with `moves`; a management correction with a bound driver is refused; a team submission with a bound driver is refused; the move sequence "applied for X, moved to Y, scores for both" stops at the move. Run, expect failures.
- [ ] Page test: one unchecked checkbox per driver registered elsewhere, labelled `Move <PSN ID> from <old> to <new>. Both teams and the driver agreed.` A suggested link to such a driver gets one too, ending `Only if you link him.` No checkbox appears for a bound driver. The page shows the refusal instead.
- [ ] Implement. `store` calls `require` for team members and `requireInAdmin` for management.
- [ ] Check the page on desktop and mobile with `playwright-cli`, screenshots in `.screenshots/`. Run, expect pass, commit `feat(lineups): register drivers on apply and confirm moves`.

### Task 5: Merges, parent teams and imports

**Files:** Modify `DriverMergeService`, `TeamParentService.change`, `CsvImportService`, `DriverSheetImportService`. Test `DriverMergeServiceTest`, `ScoredRosterChangeIT`, `TeamParentServiceIT`, `CsvImportServiceTest`, `DriverSheetImportServiceIT`.

**Interfaces:** Consumes Tasks 1 and 2.

- [ ] Merge tests: refused when both drivers raced for different organisations in one season, or when the kept registration names another organisation than the joined results; the message names the season and both teams; a source that already breaks the rule merges into a target without results. Existing merge tests with opponents assert the refusal.
- [ ] Parent tests: a change that gives a driver a second organisation in any season throws `TeamParentException` and changes nothing; an old violation elsewhere does not block it. Compare `violations` before and after the flush. A team replacement only joins teams, so one test pins that it adds no violation.
- [ ] Import tests: `givenDriverRosteredForAnotherTeam_whenImporting_thenKeepRosterAndMarkLineupAsGuest` and the sister sub-team case stay unchanged and green. A non-guest start of a driver without registration who is bound to another organisation adds an import error with the text of `requireInAdmin`. The sheet import calls `transfer` with `confirmed` true, because its preview shows the conflict with a Skip choice. A driver whom the rule or an open start holds back goes to `addConflictNotApplied`, the other rows are imported.
- [ ] Run, expect failures. Implement, run, expect pass, commit `feat(drivers): guard merges, parent teams and imports`.

### Task 6: Audit and documentation

**Files:** Modify `LineupIntegrityAuditService`, `.claude/rules/scoring.md`, `.claude/rules/discord.md`, `README.md`, wiki. Test `DataAuditServiceIT`.

**Interfaces:** Consumes `violations`.

- [ ] Test: a driver with results for two organisations gives one `LINEUPS` finding of severity `AMBIGUOUS` naming season and both teams; with one of them a guest start there is none; the seeded dev data gives none. Fix fixtures that break the rule. Run, expect failure, implement, run, expect pass.
- [ ] `scoring.md`: replace the sentences on transfers after scoring. `discord.md`: registration on apply and moves.
- [ ] Commit `feat(audit): report drivers of two organisations`. Review, open the draft pull request, wait for the complete CI.
