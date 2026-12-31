# Roster State Implementation Plan (1 of 3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Management removes drivers from a season, brings them back and renames them safely, and `/lineup` respects it.

**Architecture:** `SeasonDriver.inRoster` marks a bound driver who left. `RosterService` holds the one rule for removing and bringing back; the driver page and later `/roster` call it. `DriverService.rename` is the one way to change a PSN ID without the form.

**Tech Stack:** Java 25, Spring Boot 4, JPA, Flyway, Thymeleaf, H2 and MariaDB

**Spec:** `docs/superpowers/specs/2026-12-31-roster-command-design.md`, sections "The roster" and "Decisions in CTC Manager" (driver page)

## Global Constraints

- `DriverOrganisationRule` holds without exception. No parameter may override it. Guest starts stay an admin action in the race lineup editor.
- A move to another organisation needs an explicit confirmation that names the team the page showed.
- Writes take the season lock before they read results, in READ_COMMITTED (`PickWriteExecutor.executeReadCommitted` or `@Transactional(isolation = READ_COMMITTED)`).
- Flyway: new files only, valid on H2 and MariaDB. Backup: every new column or table needs restorer, archive normalisation or validator, and a bump of `BackupSchema.SCHEMA_VERSION`.
- Controllers delegate to services, bind form DTOs and hold no repository. No inline styles on buttons. No comment noise.
- User values in logs only through `LogSanitizer.sanitize`; prefer IDs. No PSN ID or reason in a log.
- Tests: `givenContext_whenAction_thenResult`, `@Tag("integration")` on `*IT`, database left unchanged. Run with `./scripts/test-feedback.py`, never two at once. Complete suite only in CI.
- The replay of the published `/lineup` guide in `LineupInteractionHandlerTest` and `sim/tests/test_guide_scripts.py` stay unchanged and green.
- No special handling for sequences the owner ruled out: a lineup does not change after its race.

## Review Focus

- A driver whose only result is a DNS: removal deletes the registration, and the race still shows the team (Task 2).
- A driver who stands only in a submitted lineup nobody applied: removal is refused (Task 2).
- The page offered "leaves the roster" and a result came in meanwhile: nothing happens, the admin gets a new page (Task 2).
- A rename to an own earlier PSN ID: the IDs swap, no alias equals the PSN ID (Task 3).
- A removed driver whose old lineup was applied: `/lineup` does not list the driver (Task 4).

---

### Task 1: Store the roster state

**Files:**
- Create: `src/main/resources/db/migration/V76__season_driver_in_roster.sql`, `src/main/java/org/ctc/backup/schema/RosterStateArchive.java`
- Modify: `SeasonDriver.java`, `BackupSchema.java` (43), `SeasonDriverRestorer.java`, `BackupImportService.java:909`
- Test: `RosterStateArchiveTest`, the existing backup round trip and the tests that list accepted schema versions

**Interfaces:**
- Produces: `SeasonDriver.isInRoster()/setInRoster(boolean)`, default true; `BackupSchema.ROSTER_STATE_VERSION = 43`; `static JsonNode RosterStateArchive.normalize(int version, String table, JsonNode row)`

- [ ] **Step 1: Failing tests.** `given42Archive_whenNormalizing_thenEverybodyIsInTheRoster` (a claimed `inRoster: false` becomes true), `given43Archive_whenTheFlagIsMissingOrNoBoolean_thenRefuse`, `givenOtherTable_whenNormalizing_thenSameRow`. Extend the backup round trip IT: a `SeasonDriver` with `inRoster=false` comes back as false.
- [ ] **Step 2: Run, expect failure.** `./scripts/test-feedback.py unit RosterStateArchiveTest`
- [ ] **Step 3: Implement.** Migration: `ALTER TABLE season_drivers ADD COLUMN in_roster BOOLEAN DEFAULT TRUE NOT NULL;`. Pattern: `BroadcastArchive`.
- [ ] **Step 4: Run** the unit test and the backup ITs. Expected: green.
- [ ] **Step 5: Commit** `feat(drivers): store whether a driver is still in the roster`

### Task 2: Remove and bring back

**Files:**
- Create: `src/main/java/org/ctc/domain/service/RosterService.java`
- Modify: `DriverService.assignToSeason` and `DriverTransferService.transfer` (both set `inRoster` to true), `LineupSubmissionRevisionRepository` if a query is missing
- Test: `src/test/java/org/ctc/domain/service/RosterServiceIT.java`

**Interfaces:**
- Produces:

```java
public enum Removal { DEREGISTER, DEACTIVATE }
/** What a removal would do now. */
public Removal removal(Season season, UUID driverId)
/** Why the driver cannot be removed now, empty if possible. */
public Optional<String> removalRefusal(SeasonDriver registration)
/** Under the season lock of the caller; refuses when the effect differs from {@code shown}. */
@Transactional(propagation = MANDATORY) public void remove(SeasonDriver registration, Removal shown)
@Transactional(propagation = MANDATORY) public void bringBack(SeasonDriver registration)
/** Entry points of the driver page; return the success message. */
@Transactional(isolation = READ_COMMITTED) public String removeFromSeason(UUID driverId, UUID seasonId, Removal shown)
@Transactional(isolation = READ_COMMITTED) public String bringBack(UUID driverId, UUID seasonId)
```

- [ ] **Step 1: Failing tests**, one each:
  - no result: registration gone, `Removal.DEREGISTER`, driver assignable to another organisation
  - DNS only, without a lineup row: registration gone, the race has a stored row with the old team (`keepAttribution`)
  - guest start for another team only: `DEREGISTER`
  - DNF: `DEACTIVATE`, registration stays, `isInRoster()` false, another organisation still refused
  - stored lineup row in an unfinished race: refused, message `"X is in the lineup of ABC for <matchday>. Take him out there first"`, nothing changed
  - only in the latest submitted, unapplied lineup of a sister team, as known driver and as proposal with an alias: refused with the same text
  - only in an older revision, or in a lineup of a finished race: allowed
  - `shown = DEREGISTER` although a result exists now: `BusinessRuleException` "The situation of X changed. Check again what a removal does", nothing changed
  - bring back: `isInRoster()` true; `assignToSeason` for the same team does the same
- [ ] **Step 2: Run, expect failure.** `./scripts/test-feedback.py integration RosterServiceIT --unit DriverServiceTest`
- [ ] **Step 3: Implement.** Binding means `organisations.boundTeams(season, driverId, null)` is not empty. Open lineups are `organisations.openStarts` plus the latest revision per submission of the organisation whose race is unfinished by the same test. Reuse the text of `DriverTransferService.openStart` instead of copying it. Remove the row from both `getSeasonDrivers()` collections before deleting.
- [ ] **Step 4: Run** Step 2 plus `DriverOrganisationRuleIT,OneOrganisationWritesIT`. Expected: green.
- [ ] **Step 5: Commit** `feat(drivers): remove a driver from a season and bring him back`

### Task 3: Rename

**Files:** Modify `DriverService.java`; test `DriverRenameIT.java`

**Interfaces:**
- Produces: `@Transactional(propagation = MANDATORY) public void rename(Driver driver, String psnId)`; refuses with the text of `validatePsnId`

- [ ] **Step 1: Failing tests:** new ID current and old ID alias; ID of another driver and alias of another driver refused with nothing changed; own alias becomes the PSN ID and the old PSN ID the alias; change of upper and lower case only adds no alias; `RaceLineup.psnId` of past races unchanged.
- [ ] **Step 2: Run, expect failure. Step 3: Implement** with the unique keys in mind: flush the removal of the own alias before the new PSN ID. **Step 4: Run, green.**
- [ ] **Step 5: Commit** `feat(drivers): rename a driver and keep the old PSN ID`

### Task 4: /lineup

**Files:** Modify `LineupTargetService.java` (`choices`, `submitted`), `LineupApplyService.java` (`register`), `MatchdayLineupAdminService.java` only if its choices lose a current driver; test `LineupSubmissionIT`

- [ ] **Step 1: Failing tests:** inactive driver missing in `choices`; driver removed after an applied lineup missing in `choices`; proposals and drivers of an unapplied lineup still listed; inactive driver may be submitted, and applying returns `"X is in the roster again"` and sets `inRoster`.
- [ ] **Step 2: Run, expect failure.** `./scripts/test-feedback.py integration LineupSubmissionIT,MatchdayLineupControllerIT --unit LineupInteractionHandlerTest,LineupTargetServiceTest`
- [ ] **Step 3: Implement.** Submissions with status `APPLIED` contribute nothing to `submitted`; registrations with `inRoster` false are left out of both sources.
- [ ] **Step 4: Run, green, and** `python3 -m unittest sim.tests.test_guide_scripts`
- [ ] **Step 5: Commit** `feat(discord): leave former drivers out of the lineup list`

### Task 5: Driver page

**Files:** Modify `DriverController.java`, `DriverService.DriverEditData`, `driver-form.html`, `driver-detail.html`, `drivers.html`; test `DriverControllerTest`

**Interfaces:**
- Produces: `POST /admin/drivers/{id}/remove-from-season` (`seasonId`, `shown`), `POST /admin/drivers/{id}/bring-back` (`seasonId`); both redirect to the edit page with `successMessage` or `errorMessage`

- [ ] **Step 1: Failing tests:** each season row shows "Remove from season" or, for a former driver, the badge "No longer active" and "Bring back"; the confirmation text says "leaves the roster and is free for other teams" or "stays registered, because he has results, and is no longer active"; a refusal shows as error; the hidden `shown` value is the effect from the service.
- [ ] **Step 2: Run, expect failure. Step 3: Implement.** The effect per row comes from the service in the edit data, never from the template. Confirmation text through `data-confirm`, as in `signups.html`.
- [ ] **Step 4: Run** `./scripts/test-feedback.py unit DriverControllerTest,ControllerBoundaryTest`; look at the page with `playwright-cli` on desktop and phone.
- [ ] **Step 5: Commit** `feat(drivers): manage the roster state on the driver page`

### Task 6: Audit and documentation

**Files:** Modify the `LINEUPS` part of `DataAuditService`, `.claude/rules/scoring.md`, `backup.md`, `discord.md`, `README.md`; test `DataAuditServiceIT`

- [ ] **Step 1: Failing test:** a driver with `inRoster` false in a stored lineup of an unfinished race gives one finding; the same driver in a finished race gives none.
- [ ] **Step 2 to 4:** run, implement read-only, run. **Step 5: Commit** `feat(audit): report former drivers in open lineups`
