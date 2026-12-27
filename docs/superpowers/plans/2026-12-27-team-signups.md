# Team Signups Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Teams sign up on the public website, and the owner approves or rejects them in the admin.

**Architecture:** Signups are entities in the existing domain, so backups include them. The admin decides on them and reuses `SeasonManagementService` and `TeamManagementService`. A separate stateless security chain exposes two requests under `/signup`. The static page `signup.html` calls them from the website's origin.

**Tech Stack:** Java 25, Spring Boot 4, Spring Security, Flyway (H2 and MariaDB), Thymeleaf, plain JavaScript, Playwright.

**Spec:** `docs/superpowers/specs/2026-12-27-team-signups-design.md`

## Global Constraints

- Depends on the image format plan being merged.
- Limits: team name 100, short name 10, person and Discord name 64 characters; logo 2 MB and 4096x4096 px; request 3 MB; 5 signups per hour and client; 200 open signups per season. People per role: no limit.
- One season open at a time. One manager, one steward and one Discord name are required.
- Names of people never reach logs, Discord or the website.
- Colors and logo of a known team go to the season's overrides only.
- Migration V68 and backup schema 38, or the next free numbers. Released migrations never change.
- Every Discord call obeys `OutboundPolicy`; no privileged intent.
- Repository `CLAUDE.md` applies.

## Review Focus

- Closing time passes while the page is open: the server answers 409, and the page says closed.
- Two browser tabs approve the same signup: one team, one season entry, the second gets a message.
- Name equal to a parent and its sub-team: both are offered, none is chosen.
- A signup arrives during a backup import: 503, nothing stored, the page keeps the input.
- Unknown length or a body above 3 MB: refused before it is read into memory.

---

## Pull request A: data and admin

### Task 1: Open and close signups per season

**Files:** Create `V68__team_signups.sql`; modify `Season`, `SeasonForm`, `SeasonController`, `SeasonManagementService.save`, `season-form.html`. Test `SeasonSignupIT`, migration test on MariaDB.

**Interfaces:**
- Produces: `Season.signupOpen: boolean`, `Season.signupClosesAt: Instant`, `Season.acceptsSignups(Instant now): boolean`; `SeasonRepository.findBySignupOpenTrue()`.

- [ ] Tests: closed by default; open until exactly the closing time, closed at it; opening a second season is rejected and names the first; a season whose closing time has passed does not block another; time entered as London time is stored in UTC. Run, expect failures.
- [ ] The migration adds both columns and the tables of Task 2 and 3 with foreign keys to season, season team and signup. Implement, run on H2 and MariaDB, commit.

### Task 2: Store a signup

**Files:** Create `domain/model/{TeamSignup,TeamSignupPerson,SignupStatus,TeamRole}.java`, `domain/repository/TeamSignupRepository.java`, `domain/service/TeamSignupService.java`. Test `TeamSignupServiceIT`.

**Interfaces:**
- Consumes: `Season.acceptsSignups`, `PngConverter.toPng`, `ImageContent`.
- Produces: `TeamSignupService.submit(SignupRequest request, byte[] logo): TeamSignup`; `SignupRequest(String name, String shortName, String primaryColor, String secondaryColor, String accentColor, List<Person> people)`; `Person(TeamRole role, String name, String discordName)`; `TeamRole { MANAGER, STEWARD, BROADCASTER }`; `SignupStatus { OPEN, APPROVED, REJECTED }`; `SignupRejectedException(String field, String message)`; event `TeamSignupReceived(UUID signupId)`.

- [ ] Tests: stored with 12 broadcasters; missing manager, steward or Discord name names the field; each length limit; invalid color; closed season; same name or short name ignoring case while one is open, allowed after a rejection; the 201st open signup is refused; WebP logo is stored as PNG; disguised, damaged and oversized logos are refused; a failed save leaves no file. Run, expect failures.
- [ ] Implement. The logo is checked and converted before `submit` locks the season row; the lock makes duplicates and the limit hold under parallel requests. Logos go to `/uploads/signups/<id>/`.
- [ ] `PngConverter.toPng` returns PNG and JPEG unchanged. Add `PngConverter.reencode(byte[] image, int maxSide): byte[]`, which checks the header size first and renders every format through the browser. GIF and animated files are refused.
- [ ] Run, expect pass, commit.

### Task 3: People of a season team

**Files:** Create `domain/model/SeasonTeamPerson.java`; modify `SeasonTeam`, `SeasonManagementService.updateSeasonTeam`, `SeasonController`, `season-detail.html`, the dialog script. Test `SeasonTeamPeopleIT`, browser test of the dialog.

**Interfaces:**
- Produces: `SeasonTeam.people: List<SeasonTeamPerson>` with `role`, `name`, `discordUserId`; `SeasonManagementService.savePeople(UUID seasonTeamId, List<PersonInput> people)`.

- [ ] Tests: add, change, remove and link people; removing the team from the season removes them; another team's people stay. Run, expect failures. Implement, run, commit.

### Task 4: Decide on signups

**Files:** Create `domain/service/TeamSignupDecisionService.java`, `admin/controller/TeamSignupController.java`, `admin/dto/SignupReviewForm.java`, `templates/admin/{signups,signup-review}.html`; modify `GlobalModelAdvice`, `layout.html`. Test `TeamSignupDecisionIT`, `TeamSignupControllerIT`, `TeamSignupsE2ETest`.

**Interfaces:**
- Consumes: `addTeamToSeason`, `TeamManagementService.save` and `addSubTeam`, `savePeople`.
- Produces: `approve(UUID id, SignupReviewForm form): SeasonTeam`, `reject(UUID id, String reason)`, `reopen(UUID id)`, `delete(UUID id)`, `matches(UUID id): List<Team>`, `openCount(): long`. Routes under `/admin/signups`.

- [ ] Tests: approval creates a new team, a new team below a parent, and reuses a known one; without a linked person it is refused; ticked colors and logo of a known team land on the season team and `Team` stays unchanged; a team already in the season keeps its people; a second approval changes nothing; reject, reopen and delete with logo file; only rejected signups can be deleted; the sidebar shows the count on every admin page. Run, expect failures.
- [ ] Implement in one transaction per decision with a lock on the signup. Run, inspect both pages on desktop and phone, commit.

### Task 5: Discord

**Files:** Modify `DiscordRestClient`, `DiscordGlobalConfig`, its form, page and restorer; create `discord/service/{GuildMemberSearch,SignupNotifier}.java`. Test with WireMock plus a pinned production payload.

**Interfaces:**
- Produces: `GuildMemberSearch.search(String prefix): List<MemberHit>` with `MemberHit(String userId, String username, String displayName)`; `GET /admin/signups/members?query=`; `DiscordGlobalConfig.signupChannelId`.

- [ ] Tests: the search sends `query` and `limit=20` to `/guilds/{id}/members/search`; empty, failed and disabled outbound give a message and the ID field still works; the notice holds team, season and open count, no person and `allowed_mentions` empty; a failed post leaves the signup stored; nothing is sent without a channel. Run, expect failures.
- [ ] Implement the notice as an after-commit listener on `TeamSignupReceived` through `DiscordRestClient.createBotMessage`, with the signup ID as nonce. The column belongs to V68. Run, commit.

### Task 6: Backup and audit

**Files:** Modify `BackupSchema` (38), export graph; create mix-ins and restorers for the three tables, `SignupArchive`, `SignupBackupValidator`; modify `DataAuditService`, `.claude/rules/backup.md`. Test round trip on H2 and MariaDB, `DataAuditServiceIT`.

- [ ] Tests: all fields and logo files survive; schema 37 restores with signups closed; older archives that carry the tables are rejected; an approved signup without a season team and two open seasons are reported by the audit. Run, expect failures. Implement, run, commit.

## Pull request B: public access

### Task 7: Endpoints

**Files:** Create `org/ctc/signup/web/{SignupController,SignupSecurityConfig,SignupWebConfig,SignupErrorResolver}.java`; generalise `LiveRequestLimiter` with a configurable window; modify `WebConfig`, `application.yml` (`ctc.signup.public-base-url`, `ctc.signup.discord-invite-url`, default `https://discord.gg/Wh56Z8eg93`). Test `SignupEndpointIT`.

**Interfaces:**
- Consumes: `TeamSignupService.submit`.
- Produces: `GET /signup/state` → `{"open":true,"season":"2027","closesAt":"..."}`; `POST /signup` multipart with a JSON part `signup` and an optional file `logo` → 201 `{"team":"..."}`, 400 `{"field":"...","message":"..."}`, 409, 411, 413, 429 or 503 with `{"message":"..."}`.

- [ ] Tests: every other path and method below `/signup` is refused without the admin page; admin paths stay locked; the website's origin gets CORS permission, any other none; missing length and 3 MB plus one byte are refused; the sixth signup in an hour gets 429, `/live` keeps its own count; a filled hidden field answers 201 and stores nothing; during an import 503; no log line holds a person's name. Run, expect failures.
- [ ] Implement. One JSON part avoids the server's limit on multipart parts, so the number of people stays free. One logo is converted at a time, and a request that waits longer than 10 seconds for its turn answers 503. Measure the memory use of an AVIF whose image data is larger than its container states before the endpoint opens. Run, commit.

## Pull request C: website and operation

### Task 8: Signup page

**Files:** Create `sitegen/SignupPageGenerator.java`, `templates/site/signup.html`, `static/site/js/signup.js`; modify `SiteProperties`, `SiteGeneratorService`, `templates/site/layout.html`, site CSS. Test `SignupPageGeneratorTest`, `SignupPageE2ETest`.

**Interfaces:**
- Consumes: the answers of Task 7.

- [ ] Tests: no page and no link without the configured address; open, closed, unreachable and no JavaScript; adding and removing people; picker and hex field in step and an unchosen color is not sent; errors keep the input and focus the field; a double click sends once; confirmation with the team name; no horizontal scrolling at 390 px. Run, expect failures.
- [ ] Implement, inspect on desktop and phone, commit.

### Task 9: Operation and documentation

**Files:** Modify `deploy/guides/{host,operations}.md`, `docs/deployment/acceptance.md`, `.claude/rules/{live,site,admin-ui,deploy-ops}.md`, `CLAUDE.md`, `README.md`, the env examples; wiki after the merge.

- [ ] Document the Funnel route `/signup` on 443 with enabling, checking from outside and removing, both settings and the check that `/admin` stays unreachable.
- [ ] Run the deployment script tests, commit.
- [ ] After the deployment the route and the public address are set up on the Box, and the signups channel is entered in the Discord settings once the bot is connected. A test signup from outside the Tailnet is approved and removed together with the owner.
