# /roster Command Implementation Plan (2 of 3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Team managers request roster changes with `/roster`, management decides per driver, and both sides are told.

**Architecture:** `RosterRequest` rows, judged by one `RosterAssessor` that the dialog, the admin page and the decision share. `RosterRequestService` stores and withdraws, `RosterDecisionService` decides under the season lock and changes the roster only through `RosterService`, `DriverService.rename` and `DriverTransferService`. Dialog and notices follow `/lineup` and `SignupNotifier`.

**Tech Stack:** Java 25, Spring Boot 4, JPA, Flyway, Thymeleaf, JDA behind the gateway ports

**Spec:** `docs/superpowers/specs/2026-12-31-roster-command-design.md`. Starts after plan 1 is merged.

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
- The bot never names the other team of a driver who is registered elsewhere but has not raced there.
- All bot answers are private, escaped, without mentions, within 25 options per select, 12 actions and 100 characters per option.

## Review Focus

- A request that was a plain removal when the page loaded and would only deactivate now: stays open and is named (Task 4).
- Two teams ask for the same free driver: after the first approval the second needs a move (Task 4).
- A manager loses the role while the dialog is open: sending is refused (Task 2, 3).
- A double click on Send, and a repeated click after a lost answer: stored once (Task 3).
- A roster and a request list longer than one Discord message or select: readable and complete (Task 5).

---

### Task 1: Store requests

**Files:**
- Create: `V77__roster_requests.sql`, `domain/model/RosterRequest.java`, `RosterRequestKind`, `RosterRequestStatus`, `domain/repository/RosterRequestRepository.java`, `backup/schema/RosterRequestBackupValidator.java`, `backup/restore/entity/RosterRequestRestorer.java`
- Modify: `DiscordGlobalConfig` and its form, service, controller, page and restorer (`teamManagerRoleId`), `BackupSchema` (44), `BackupImportService`, `DriverMergeService`, `SeasonManagementService.delete`, `DataAuditService`
- Test: `RosterRequestBackupValidatorTest`, `BackupRowBudgetTest`, `RosterRequestPersistenceIT`, `DataAuditServiceIT`, the Discord config tests

**Interfaces:**
- Produces: `RosterRequestKind { ADD, REMOVE, RENAME, BRING_BACK }`, `RosterRequestStatus { OPEN, APPROVED, REJECTED, WITHDRAWN, CLOSED }`; `RosterRequest` with `id, season, team` (main team)`, kind, driver` (null for a new driver)`, psnId` (proposed or new PSN ID)`, displayName, batchId, position, channelId, submittedBy, submittedAt, status, decidedBy, decidedAt, reason`; repository `findBySeasonIdAndStatus`, `findByBatchIdOrderByPosition`, `countByStatus`, `countBySeasonIdAndStatus`; `BackupSchema.ROSTER_REQUESTS_VERSION = 44`

- [ ] **Step 1: Failing tests:** archive 43 with rows refused; 44 accepts a valid row and refuses unknown kind or status, a decision without time, a rejection without reason, REMOVE without driver, RENAME without PSN ID, a non-numeric channel, a repeated batch position; archive 43 restores a null role; merge moves requests to the kept driver; deleting a season with open requests is refused with their number, with decided ones it works; the audit reports what the validator refuses.
- [ ] **Step 2: Run, expect failure. Step 3: Implement.** Table `roster_requests` with foreign keys to season, team and driver, unique `(batch_id, position)`, `reason VARCHAR(300)`, CASE based checks for kind and status. `team_manager_role_id VARCHAR(32) NULL`. Validator and audit share one predicate class.
- [ ] **Step 4: Run** on H2 and once with `--docker` on MariaDB. **Step 5: Commit** `feat(roster): store roster requests`

### Task 2: Access

**Files:** Modify `PickAccessService.java`; create `domain/picks/RosterActor.java`, `domain/picks/RosterAccessException.java`; test `RosterAccessTest`

**Interfaces:**
- Produces: `RosterActor PickAccessService.authorizeRoster(String guildId, String channelId, String userId)` with `record RosterActor(String guildId, String channelId, String userId, UUID seasonId, UUID teamId, long generation)`, `teamId` being the main team of the season's active team; `void recheckRoster(RosterActor actor)` inside a transaction. `RosterAccessException extends BusinessRuleException` carries a text the bot may show.

- [ ] **Step 1: Failing tests** with the exact texts:
  - no role ID configured: `"The Team Manager role is not set up yet. Ask management to enter it in CTC Manager"`
  - member without it: `"Only team managers can manage the roster. You need the Team Manager role"`
  - no active season: `"There is no active season"`; channel not bound for it: `"This channel is not linked to a team of the active season"`
  - team role missing: `TeamRoleRequiredException` as today; public channel, foreign guild, match channel: unavailable as today
  - a replaced team resolves to its successor, a sub-team to its main team
- [ ] **Step 2 to 4.** Extract the shared part of `authorizeChannel` so that both read the roles once. `PickAccessServiceTest` stays green. **Step 5: Commit** `feat(roster): let only team managers of a team channel in`

### Task 3: Judge, send and withdraw

**Files:** Create `domain/service/RosterAssessor.java`, `RosterRequestService.java`, `domain/picks/RosterChange.java`, `RosterView.java`; test `RosterRequestServiceIT`

**Interfaces:**
- Produces:

```java
public record RosterChange(RosterRequestKind kind, UUID driverId, String psnId, String displayName) {}
/** token identifies the shown state; two equal tokens mean the same effect. */
public record Assessment(State state, String token, String text, List<DriverSearchService.Hit> similar) {
    public enum State { FREE, NEW, NEW_SIMILAR, MOVE, BRING_BACK, DEREGISTER, DEACTIVATE, RENAME, REFUSED, DONE }
    public boolean collective() // FREE, NEW, BRING_BACK, DEREGISTER, DEACTIVATE, RENAME
}
Assessment RosterAssessor.assess(Season season, Team team, RosterChange change)        // admin wording, names the other team
Assessment RosterAssessor.assessForTeam(Season season, Team team, RosterChange change) // MOVE without the team
RosterView RosterRequestService.view(RosterActor actor)
List<UUID> RosterRequestService.send(RosterActor actor, UUID batchId, List<RosterChange> changes)
int RosterRequestService.withdraw(RosterActor actor, Set<UUID> requestIds)
```

- `RosterView(String team, String season, List<LineupChoice> active, List<LineupChoice> former, List<RosterRequest> open, List<RosterRequest> rejected)`; rejected holds 14 days

- [ ] **Step 1: Failing tests:** every state of `Assessment` once; ADD of a former driver becomes BRING_BACK, ADD with a PSN ID or alias that exists by now counts for that driver; registered for the organisation and in the roster is DONE; MOVE text for the team is `"management checks the change of team"` and contains no short name; bound elsewhere, open lineup and taken PSN ID refuse the whole send and store nothing; second open request for the same driver or PSN ID refused, in the batch and against stored ones; 21 changes and the 51st open request refused; same `batchId` twice stores once and returns the same IDs; role lost before sending refuses; withdraw works for another manager's request of the organisation, not for another organisation's or a decided one.
- [ ] **Step 2 to 4.** Writes through `PickWriteExecutor.executeReadCommitted`, season lock, then `recheckRoster`. PSN ID rule: `LineupPayload.Entry.proposal`. `send` publishes `RosterRequestsReceived(UUID batchId)`, not on a replay. **Step 5: Commit** `feat(roster): send and withdraw roster requests`

### Task 4: Decide

**Files:** Create `domain/service/RosterDecisionService.java`; test `RosterDecisionServiceIT`

**Interfaces:**
- Produces:

```java
public record Shown(UUID requestId, String token) {}
public record Outcome(int done, List<String> notes) {}
Outcome approveAll(List<Shown> shown, ManagementPickActor actor)
/** link: existing driver for a new one, null creates; movedFrom: the team the ticked move named, or null. */
String approve(Shown shown, UUID link, UUID movedFrom, ManagementPickActor actor)
void reject(UUID requestId, String reason, ManagementPickActor actor)
void close(UUID requestId, ManagementPickActor actor)
```

- [ ] **Step 1: Failing tests:** effect of each kind in the database; changed token leaves the request open with `"<PSN ID>: the situation changed, check it again"`; MOVE without `movedFrom`, with another team, and in `approveAll` refused; NEW_SIMILAR without a choice refused; link to a free driver registers that driver; link to a driver of another organisation stores the link, leaves the request open and says that the move has to be confirmed; second team's request for the same driver turns into MOVE after the first approval; one failing request in `approveAll` leaves the others approved; reject needs 1 to 300 characters; close only for DONE; decided requests refuse every further decision.
- [ ] **Step 2 to 4.** One transaction per request. The new driver, the link and the move reuse the code paths of `LineupApplyService` (extract, do not copy). After the loop one `RosterDecided(List<UUID> requestIds)` event per call, published so that it fires after the last commit. **Step 5: Commit** `feat(roster): approve and reject roster requests`

### Task 5: Dialog

**Files:** Create `discord/picks/RosterInteractionHandler.java`, `RosterSessionStore.java`; modify `PickGatewayDispatcher` (`COMMANDS`, `reusesPrivateMessage`, `feature` "Rosters are"), `PickGatewayConfiguration`, `DiscordRestClient.registerRosterGuildCommand` (name `roster`, description `"Manage the drivers of your team"`), `PrivatePicksAdminService`, `PrivatePicksController` (`/picks/register-roster-command`) and its page; test `RosterInteractionHandlerTest`, dispatcher and registration tests

**Interfaces:** Consumes Task 2 and 3 and `DriverSearchService.search`. Button labels: `Add driver`, `Remove driver`, `Change PSN ID`, `Bring back driver`, `Withdraw request`, `Send N changes` (`Send 1 change`), `Discard`, `Back`. Select placeholders: `Choose a driver`, `Choose requests`. Modal fields: `PSN ID`, `Display name (optional)`, `New PSN ID`.

- [ ] **Step 1: Failing tests:** the overview text of the spec; each button's path up to the pending list; the removal note for both effects; similar names offered before a new driver; buttons without a use are missing; nothing reaches the service before Send; refusal at Send keeps the pending changes; after Send the overview shows them as waiting; 60 drivers page; long lists stay complete; expired and foreign dialogs refused with "Use /roster to start again."; access texts of Task 2 shown.
- [ ] **Step 2 to 4.** Move what both dialogs share (search result with similar names, paging) into one helper; the `/lineup` texts must not change. **Step 5: Commit** `feat(discord): add the /roster command`

### Task 6: Admin page

**Files:** Create `admin/controller/RosterRequestController.java`, `admin/service/RosterRequestAdminService.java`, `admin/dto/RosterDecisionForm.java`, `templates/admin/roster-requests.html`; modify `layout.html`, `GlobalModelAdvice` (`openRosterRequests`, active route), `MatchdayLineupAdminService.Detail` and its page (rejection notice), `admin.css` (append only); test `RosterRequestControllerIT`, `MatchdayLineupControllerIT`

**Interfaces:** `GET /admin/roster-requests?seasonId=` (missing: active season, empty: all), `POST /approve-selected`, `POST /{id}/approve`, `/{id}/reject`, `/{id}/close`

- [ ] **Step 1: Failing tests:** groups by team with the assessment text; checkbox only for collective states; move tick names both teams and is unchecked; choice "Create new driver" or existing driver without preselection; REFUSED offers only reject, DONE only close; a refusal keeps the typed reason; menu count; a selected request that changed stays open and is named in the message; the lineup page shows `"<PSN ID>: roster request rejected on <date>: <reason>"` for a driver or proposal unless a later request was approved.
- [ ] **Step 2 to 4.** Actor as in `MatchdayLineupAdminService.actor`. Selected requests travel as one field each `id|token`. Works without JavaScript. Check desktop and phone with `playwright-cli`. **Step 5: Commit** `feat(admin): decide roster requests`

### Task 7: Notices

**Files:** Create `discord/service/RosterNotifier.java`; modify the label and hint of `signupChannelId` in `discord-config.html` ("Signups and roster requests channel ID"); test `RosterNotifierTest`, `RosterNotifierIT`

- [ ] **Step 1: Failing tests:** management text `"New roster requests: ` + team in inline code + ` for <season>, N changes. Open roster requests: M"` without a PSN ID; team text lists each driver with `approved`, `rejected: <reason>` or `already in the roster`, split below 2000 characters, one message per channel, only to a channel still bound for that season; nothing without configuration, with outbound off, during a restore or after a rollback; a failure logs ID and class only; the real transaction proxy runs.
- [ ] **Step 2 to 4.** Share queue, epoch and nonce handling with `SignupNotifier` by extracting it. **Step 5: Commit** `feat(discord): tell management and teams about roster requests`

### Task 8: Documentation

- [ ] `.claude/rules/discord.md`, `admin-ui.md`, `backup.md`, `README.md`, `docs/operations/discord-integration.md` (role, register button), wiki draft in the plan workspace. Commit `docs(roster): describe the /roster command`
