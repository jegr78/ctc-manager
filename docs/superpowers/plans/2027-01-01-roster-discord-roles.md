# Discord Team Role Follows the Roster Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Management links drivers to Discord accounts in CTC Manager, and the team role is given and removed with the roster.

**Architecture:** `Driver.discordUserId` holds the link, written only by `DriverAccountService`. Roster writes publish `RosterMoved` inside their transaction; `RosterMoves` collects the committed ones for the current web request. The controller then calls `TeamRoleService`, which judges the stored state again, calls Discord outside any transaction and returns texts for the page.

**Tech Stack:** Java 25, Spring Boot 4, JPA, Flyway, Thymeleaf, RestClient, WireMock, Python stand-in under `sim/`

**Spec:** `docs/superpowers/specs/2027-01-01-roster-discord-roles-design.md`

## Global Constraints

- `/roster` and every other Discord dialog stay unchanged. Only CTC Manager links a driver to an account.
- Leaving the roster removes the role directly, whether the driver has results or not.
- A suggested account is filled in wherever exactly one member fits. No link is stored without an admin's click.
- A Discord failure never undoes or blocks a roster decision. One attempt through `discordAccessRestClient`, no HTTP inside an SQL transaction.
- Only the active season changes roles. Driver sheet, CSV import, restore and activating a season change none.
- The app touches only roles stored on teams, never one that is also the Team Manager role, a staff role or the guild ID (@everyone).
- The member list needs the Server Members intent. Without it every page still works by hand. The list is never stored.
- Discord user IDs never reach a log, an exception text, `toString`, the website, `/stats` or racecast data. Logs name driver and team by ID and the error category.
- Flyway: only the new V78, valid on H2 and MariaDB. `BackupSchema.SCHEMA_VERSION` becomes 45.
- Controllers delegate, bind form DTOs and hold no repository. No inline styles on buttons. No comment noise, no plan or task references in code.
- Read `.claude/rules/discord.md`, `backup.md` and `admin-ui.md` with the Read tool before the first change.
- Tests: `givenContext_whenAction_thenResult`, `@Tag("integration")` on `*IT`, shared database left unchanged. Run `./scripts/test-feedback.py`, never two at once. The complete suite runs only in CI.

## Review Focus

- The driver is put back into the roster between decision and role change: the role follows the stored state and is not removed (Task 3).
- Main team and sub-team, or old and new team, share one role: a move never removes the role it just gave (Task 3).
- Two admins link the same account at the same moment: one gets a readable refusal, not an error page (Task 1).
- The linked person left the server: removing the driver succeeds, and the page says the account is not on the server (Task 3).
- Discord stops answering in the middle of "Approve selected": all approvals stay, the remaining drivers are named, the page does not wait for each (Task 3, 6).

---

### Task 1: Store the link

**Files:**
- Create: `src/main/resources/db/migration/V78__driver_discord_account.sql`, `domain/service/DriverAccountService.java`, `backup/schema/DriverAccountArchive.java`, `backup/schema/DriverAccountBackupValidator.java`
- Modify: `domain/model/Driver.java`, `domain/repository/DriverRepository.java`, `domain/service/DriverMergeService.java`, `backup/restore/entity/DriverRestorer.java`, `backup/schema/BackupSchema.java`, `backup/service/BackupImportService.java` (normalisation near line 920, validators near line 1003), `admin/service/RosterRequestAuditService.java`
- Test: `DriverAccountServiceIT`, `DriverAccountArchiveTest`, `DriverAccountBackupValidatorTest`, `DriverAccountBackupRoundTripIT`, `DriverMergeServiceTest`, `DataAuditServiceIT`; raise 44 to 45 in `BackupSchemaGuardIT`, `TyreArchiveValidationTest`, `DisqualificationBackupIT`

**Interfaces:**
- Produces:
  - `Driver.discordUserId` (`VARCHAR(32) NULL`, constraint `uk_drivers_discord_user_id`), excluded from `@ToString`; `Driver.notOnDiscord` (`BOOLEAN DEFAULT FALSE NOT NULL`), cleared by every link
  - `void DriverAccountService.markNotOnDiscord(UUID driverId, boolean marked)`, own transaction, refused for a driver with an account
  - `Optional<Driver> DriverRepository.findByDiscordUserId(String)`
  - `void DriverAccountService.link(Driver driver, String userId)`, `Propagation.MANDATORY`, for a driver without an account; the same account again is fine
  - `Optional<String> DriverAccountService.change(UUID driverId, String userId, String shownUserId)`, own transaction; blank clears; returns the account the driver had before if it changed
  - `BackupSchema.DRIVER_ACCOUNTS_VERSION = 45`

- [ ] **Step 1: Write failing tests** with these exact refusals (`BusinessRuleException`):

| Test | Text |
|---|---|
| `givenNoSnowflake_whenLink_thenRefused` | `Discord user ID of <psn> must have 17 to 20 digits` |
| `givenAccountOfOtherDriver_whenLink_thenNamesHim` | `This Discord account belongs to <other psn>` |
| `givenDriverWithOtherAccount_whenLink_thenRefused` | `<psn> has another Discord account. Change it on the driver page` |
| `givenStaleShownAccount_whenChange_thenRefused` | `The Discord account of <psn> changed. Reload the page` |
| `givenTwoAccounts_whenMerge_thenRefused` (also for the preview) | `Both drivers have a Discord account. Clear one on the driver page first` |

  Further tests: two concurrent `change` calls with one account (`ConcurrentAttempts`) give one success and the second text; a merge moves the account of the source to a target without one; `new Driver(..)` with an account has a `toString()` without it; the audit reports an invalid stored value without quoting it.

- [ ] **Step 2: Write failing backup tests:** archive 44 restores `null`; archive 44 with a value is refused; archive 45 is refused for a value that is not text of 17 to 20 digits for one account on two drivers and for an account with the mark, naming driver IDs only; a round trip keeps the account.
- [ ] **Step 3: Run, expect failure:** `./scripts/test-feedback.py unit 'DriverAccount*Test,DriverMergeServiceTest'`
- [ ] **Step 4: Implement.** Validity comes from `SignupText.isDiscordId` everywhere. `link` and `change` use `saveAndFlush` and turn a `DataIntegrityViolationException` into the text "belongs to" without a name: `This Discord account belongs to another driver`. The merge clears the source and flushes before it sets the target. The validator takes the row budget of 100,000 like its neighbours.
- [ ] **Step 5: Run** the unit tests, then `./scripts/test-feedback.py integration 'DriverAccount*IT' --unit DriverMergeServiceTest`, once more with `--docker`. Expected: PASS.
- [ ] **Step 6: Commit** `feat(drivers): store the Discord account of a driver`

### Task 2: Role calls to Discord

**Files:**
- Modify: `discord/DiscordRestClient.java`, `discord/exception/DiscordNotFoundException.java`, `DiscordApiExceptionMapper.java`, `sim/discord_standin/server.py`
- Test: `DiscordRestClientIT`, `DiscordApiExceptionMapperTest`, `sim/tests/test_discord_standin.py`

**Interfaces:**
- Produces: `void addMemberRole(String guildId, String userId, String roleId) throws DiscordApiException`, `void removeMemberRole(...)` with the same parameters; `boolean DiscordNotFoundException.isUnknownMember()` (code 10007) beside `isUnknownMessage()`

- [ ] **Step 1: Write failing tests** against the real format: `PUT` and `DELETE /api/v10/guilds/{guild}/members/{user}/roles/{role}`, no body, answer 204. Error bodies `{"message": "Unknown Member", "code": 10007}` and `{"message": "Unknown Role", "code": 10011}` with 404 (only the first is an unknown member), `{"message": "Missing Permissions", "code": 50013}` and `{"message": "Missing Access", "code": 50001}` with 403. A 503 and a 429 are requested exactly once.
- [ ] **Step 2: Write failing stand-in tests:** both calls answer 204 and change the roles of `GET .../members/{user}`; repeating them answers 204; unknown member and role answer as above.
- [ ] **Step 3: Run, expect failure. Step 4: Implement** with the `access` client. The stand-in gets the two routes beside `Handler.member`.
- [ ] **Step 5: Run** `./scripts/test-feedback.py integration DiscordRestClientIT --unit DiscordApiExceptionMapperTest` and `python3 -m unittest sim.tests.test_discord_standin`. Expected: PASS.
- [ ] **Step 6: Commit** `feat(discord): give and remove member roles`

### Task 3: Decide and change roles

**Files:**
- Create: `domain/service/RosterMoved.java`, `discord/service/RosterMoves.java`, `discord/service/TeamRoleService.java`, `discord/service/RoleReport.java`
- Modify: `domain/service/RosterService.java`, `domain/service/DriverService.java`
- Test: `TeamRoleServiceTest`, `RosterMovesIT`

**Interfaces:**
- Consumes: Task 1 `Driver.discordUserId`, Task 2 client methods, existing `fetchAccessMember`
- Produces:
  - `record RosterMoved(UUID seasonId, UUID driverId, UUID leftTeamId)`; `leftTeamId` is the team of the registration before a removal or a move to another organisation, otherwise null
  - `List<RosterMoved> RosterMoves.drain()`, filled by `@TransactionalEventListener(AFTER_COMMIT)` in a request attribute, empty and silent outside a web request
  - `RoleReport TeamRoleService.applyMoves()` for the drained moves
  - `RoleReport TeamRoleService.relink(UUID driverId, String previousUserId)`, `previousUserId` may be null
  - `RoleReport TeamRoleService.give(UUID driverId)`
  - `record RoleReport(List<String> notes, List<String> warnings)`

- [ ] **Step 1: Write failing `RosterMovesIT`:** register, bring back, remove (both kinds), move, and `DriverService.assignToSeason` with a change each publish one event; an assignment that changes nothing, a rollback, a driver sheet import and a CSV import leave `drain()` empty; a second `drain()` is empty.
- [ ] **Step 2: Write failing `TeamRoleServiceTest`** with a mocked client. Rules:
  - Read season, registration and account anew in a read-only transaction, then call Discord outside it. An inactive season is skipped.
  - In the roster: `PUT` the effective role of the registration's team.
  - With `leftTeamId`, and the driver not in a roster of that organisation now: remove the roles of the main team and all sub-teams of that team and of its successor in the season, except the role just given and roles the member lacks.
  - The member is read before a removal. He keeps all roles if he has the Team Manager role, or if `SeasonTeamPerson.discordUserId` of a team of that organisation in the season equals the account.
  - `relink` applies the removal to the previous account with the same exception, then gives the role to the new one.
  - Hold `ImportLockService.tryEnterWriter()` while it runs and leave it in `finally`. Without admission, outbound access or guild ID nothing is called.
- [ ] **Step 3: Assert the exact texts.** `<team>` is the short name of the team that owns the role:

| Case | List | Text |
|---|---|---|
| Given | notes | `<psn> has the Discord role of <team>` |
| Removed | notes | `<psn> no longer has the Discord role of <team>` |
| Nothing to remove | notes | `<psn> did not have the Discord role of <team>` |
| No account | notes | `<psn> has no Discord account here. No role was changed` |
| Kept | warnings | `<psn> keeps the Discord role of <team>, because the account belongs to a team manager or contact` |
| Team without role | warnings | `<team> has no Discord role. Choose it on the team page` |
| Protected role | warnings | `The Discord role of <team> is also a management or staff role. It was not changed` |
| 10007 | warnings | `The Discord account of <psn> is not on the server` |
| 403 | warnings | `The bot may not change the Discord role of <team>. Check "Manage Roles" and the position of its role` |
| Any other failure, integrations off, restore | warnings | `The Discord role of <psn> was not changed. Change it in Discord` |

  A failure other than 403 or 404 ends the run: the remaining drivers get the last text without another call.
- [ ] **Step 4: Run, expect failure. Step 5: Implement.** Publish from `RosterService.register`, `bringBack(SeasonDriver)`, `remove` and `DriverService.assignToSeason`, not from `DriverTransferService`, because the driver sheet import uses it. Capture the old team and roster state before the transfer.
- [ ] **Step 6: Run** `./scripts/test-feedback.py integration RosterMovesIT --unit TeamRoleServiceTest`. Expected: PASS.
- [ ] **Step 7: Commit** `feat(discord): let the team role follow the roster`

### Task 4: Member list and suggestions

**Files:**
- Create: `discord/service/GuildMemberDirectory.java`, `discord/service/AccountSuggestions.java`
- Modify: `discord/DiscordRestClient.java`, `sim/discord_standin/server.py`
- Test: `GuildMemberDirectoryTest`, `AccountSuggestionsTest`, `DiscordRestClientIT`, `sim/tests/test_discord_standin.py`

**Interfaces:**
- Produces:
  - `List<ListedMember> DiscordRestClient.listGuildMembers(String guildId, String after)`: `GET /guilds/{id}/members?limit=1000&after=..`
  - `record Member(String userId, String username, String displayName, Set<String> names, Set<String> roleIds)`, opaque `toString`
  - `Listing GuildMemberDirectory.load()` with `record Listing(List<Member> members, String problem)`; bots left out; `problem` is null or the text for the admin
  - `Map<K, Member> AccountSuggestions.suggest(Map<K, Wanted> wanted, List<Member> members, Set<String> linked)` with `record Wanted(Set<String> names, Set<String> roleIds)`

- [ ] **Step 1: Write failing tests:** two pages of 1,000 are joined through `after`; a 403 gives `Discord does not show the member list. Switch on "Server Members Intent" for the bot in the Developer Portal`; no answer gives `Discord did not answer, so there are no suggestions`; integrations off ask nothing.
- [ ] **Step 2: Write failing suggestion tests:** equal name with role beats similar with role beats equal without role; similar without role gives nothing; two fitting members give nothing; two drivers with one member give nothing; linked members are left out.
- [ ] **Step 3: Implement** with `DriverNameComparison`. **Step 4: Run.** **Step 5: Commit** `feat(discord): suggest the account of a driver by name`

### Task 5: Driver page

**Files:**
- Create: `static/admin/js/member-search.js`, `templates/admin/fragments/member-search.html`, `admin/controller/RoleFlash.java`
- Modify: `admin/controller/DriverController.java`, `templates/admin/driver-form.html`, `static/admin/js/signup-review.js`, `signup-review.html`, `signup-new.html`, `fragments/signup-fields.html`, `static/admin/css/admin.css` (append only)
- Test: `DriverControllerTest`, `RoleFlashTest`, the existing signup tests

**Interfaces:**
- Consumes: `DriverAccountService.change`, `TeamRoleService.applyMoves`, `relink`, `give`
- Produces:
  - `static void RoleFlash.add(RedirectAttributes redirect, RoleReport report)`: appends notes to `successMessage` and warnings to `warningMessage`, joined with `". "`, and keeps what is there
  - Fragment `member-search :: field(id, value, psnId)` with an input named `discordUserId`; the script connects every `[data-member-search]` to the `discordUserId` input of its `[data-member-fields]` ancestor and reads `data-member-search-url` from the nearest ancestor

- [ ] **Step 1: Write failing controller tests:** `POST /admin/drivers/{id}/discord-account` (`discordUserId`, `shown`) stores, clears and refuses with the texts of Task 1, and shows the report; `POST /admin/drivers/{id}/discord-role` gives the role; assign, bring back and remove add the report to their message; a role warning never turns a success into an error.
- [ ] **Step 2: Run, expect failure. Step 3: Implement.** A section "Discord account" in a card of its own after the driver form, with field, search, "Save account" and "Give team role". The second button appears only with an account and a roster place in the active season. Move the search code out of `signup-review.js` without changing its texts; it keeps calling `/admin/signups/members`. The field works by hand without JavaScript. A driver without an account gets the suggestion filled in, with the roles of his organisation in the active season. The mark "Not on Discord" can be set and taken back here.
- [ ] **Step 4: Extend the question before a removal** (`SeasonRow.removalQuestion`) by ` His Discord role is removed too.` with an account and ` Check his Discord role by hand.` without one.
- [ ] **Step 5: Run** `./scripts/test-feedback.py unit 'DriverControllerTest,RoleFlashTest,TeamSignup*Test'`. Expected: PASS.
- [ ] **Step 6: Check visually** with `playwright-cli` on desktop and mobile: driver page, signup review and new signup, with and without hits. Screenshots go to `.screenshots/`.
- [ ] **Step 7: Commit** `feat(drivers): link a Discord account on the driver page`

### Task 6: Roster requests and lineups

**Files:**
- Modify: `domain/service/RosterDecisionService.java`, `admin/dto/RosterDecisionForm.java`, `admin/service/RosterRequestAdminService.java`, `admin/controller/RosterRequestController.java`, `admin/controller/MatchdayLineupController.java`, `templates/admin/roster-requests.html`
- Test: `RosterDecisionServiceIT`, `RosterRequestControllerIT`, the tests of `MatchdayLineupController`

**Interfaces:**
- Consumes: `DriverAccountService.link`, `TeamRoleService.applyMoves`, `RoleFlash.add`, the fragment of Task 5, `AccountSuggestions` of Task 4
- Produces: `Approval approve(Shown shown, UUID link, boolean create, UUID movedFrom, String account, ManagementPickActor actor)`; `RosterDecisionForm.discordUserId`; `Item.account()` (stored Discord ID or null), `Item.accountField()`, `Item.roleNote()`

- [ ] **Step 1: Write failing `RosterDecisionServiceIT`:** approving a new, a free, a brought back and a moved driver with an account stores both in one transaction; a refused account leaves request and roster unchanged; an existing driver chosen for a new one keeps his account when the field is empty and refuses a different one; linking a driver who needs a move stores no account, and the message ends with `Choose the Discord account again`; approval without an account works as before.
- [ ] **Step 2: Write failing `RosterRequestControllerIT`:**
  - The optional field "Discord account" stands at add and bring back requests whose driver has no account; otherwise the page names the account. A suggestion is filled in with the hint `Suggested by name. Check it`, also when the request would create a new driver.
  - A removal shows `Removes the Discord role of <team> from <account>` or `No Discord account linked. Check the role in Discord`.
  - After a refusal the typed account stays.
  - "Approve selected" shows the reports of all approved requests, each text once, beside its own notes, and sends no account.
  - A Discord failure leaves the request approved and shows the warning.
  - Rejecting and closing call Discord never.
- [ ] **Step 3: Write a failing test for an applied lineup:** a linked driver who joins the roster through it gets the role, and the message says so. Labels of the lineup page stay unchanged.
- [ ] **Step 4: Run, expect failure. Step 5: Implement.** Account names come from `GuildMemberNames` together with the managers, outside the transaction; without an answer the page shows the ID. Controllers call `applyMoves()` after the service returned.
- [ ] **Step 6: Run** `./scripts/test-feedback.py integration 'RosterDecisionServiceIT,RosterRequestControllerIT' --unit RosterNotifierTest`. Expected: PASS, and the message to the team is unchanged.
- [ ] **Step 7: Check visually** on desktop and mobile with an add, a removal, a move and a refused request.
- [ ] **Step 8: Commit** `feat(roster): link the Discord account when approving a driver`

### Task 7: Link many drivers

**Files:**
- Create: `admin/service/DriverAccountAdminService.java`, `admin/controller/DriverAccountController.java`, `admin/dto/DriverAccountsForm.java`, `templates/admin/driver-accounts.html`
- Modify: `templates/admin/drivers.html` (link "Link Discord accounts")
- Test: `DriverAccountControllerIT`, `DriverAccountAdminServiceTest`

**Interfaces:**
- Consumes: `DriverAccountService.change`, `markNotOnDiscord`, `TeamRoleService.relink`, `GuildMemberDirectory`, `AccountSuggestions`
- Produces: `GET /admin/drivers/discord-accounts?teamId=`, `POST` on the same address with `teamId` and `accounts[<driverId>]` = user ID, `none` for "Not on Discord" or empty

- [ ] **Step 1: Write failing tests:** the page lists roster drivers of the organisation without account and mark, offers only members with one of its roles, orders similar names first and selects the suggestion; empty values change nothing; `none` sets the mark; the same account for two drivers refuses the second with the text of Task 1 and stores the first; a driver of another team in the form is refused; without the member list the page names the problem; without an active season it says `There is no active season`.
- [ ] **Step 2: Implement. Step 3: Run. Step 4: Check visually** on desktop and mobile with 30 drivers.
- [ ] **Step 5: Commit** `feat(drivers): link the Discord accounts of a team at once`

### Task 8: Documentation and release

**Files:** `README.md`, `.claude/rules/discord.md`, `admin-ui.md`, `backup.md`, `docs/operations/discord-integration.md`, the wiki

- [ ] **Step 1: Write the rules:** who may write the link, the events and why imports stay out, removal with its exception, the protected roles, V78/schema 45. In the operations guide: the Server Members intent is on and why, Manage Roles also gives and removes team roles, and "Move the bot role above all team roles".
- [ ] **Step 2: Prove that nothing leaks:** `grep -rn "discordUserId" src/main` shows no hit in `sitegen`, `racecast` or `discord/picks`, and no log call.
- [ ] **Step 3: Run** `python3 -m unittest sim.tests.test_guide_scripts`. Expected: PASS without a changed guide.
- [ ] **Step 4: Review** the whole branch, fix the findings, commit `docs(roster): describe Discord roles`.
- [ ] **Step 5:** Fetch and rebase on `origin/master`, open the pull request assigned to jegr78 and land it once the complete CI is green. Squash subject: `feat(roster): let the Discord team role follow the roster (#<PR>)`.
- [ ] **Step 6:** Update the wiki after the owner agrees. Deploy only when the owner asks. Afterwards the owner tries one real approval and one removal on the server.
