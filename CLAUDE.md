# CTC Manager

Community Team Cup — Gran Turismo Racing League Manager

---

## Area rules

Feature invariants live in `.claude/rules/*.md`. A rule file loads when a file matching its `paths` is opened with the Read tool; reading through Bash or a subagent does not trigger it. Before changing an area, read its rule file explicitly:

* `scoring.md`: race import, score writes, team penalties, DSQs, race start times, phase tie-break, walkovers, Swiss rounds, standings, active season, tyre families, lobby rules, time progression, track environment, season rule documents, race car presentation
* `car-pools.md`: season car pools and One-Make definitions
* `backup.md`: walkover/pool backups and legacy backup fixtures
* `discord.md`: Gateway, picks, pick windows and publication, lineups, `/stats`, incidents, match channels, `sim` profile
* `racecast.md`: racecast league service and broadcast graphics
* `live.md`: live scoring state, `/admin/races/{id}/live`, public `/live/{token}` page, public `/signup` requests, limits per client, results editor prefill
* `catalog-media.md`: GT7 sync and metadata, image downloads and galleries, music, cutouts, trailers, GT7 car shots, GT-Engine maps, lobby category
* `site.md`: site generation, career profiles, share buttons and kit, info graphics, public templates, Pages publication, public incidents
* `admin-ui.md`: admin editors, team signup review, imports, admin CSS and navigation
* `deploy-ops.md`: recovery, rollout, release, CI partitions, browser cache, deployment, host provisioning, dependencies
* `quality-gates.md`: SpotBugs, CodeQL and Checkstyle details

New feature invariants go into the matching rule file, not here.

## Operations prohibitions

* Never reboot the shared Box: it serves home LAN DNS through Pi-hole.
* Never remove an ambiguous stale `.ctc-manager.lock`, and never target unrelated projects, ports or volumes.
* Never create a new `storageGeneration`; it is a permanent volume prefix.
* Run `deploy/setup-host.sh --apply` only from verified operator-owned source, never through a CTC-writable helper as host root.
* Never mount credentials or the Docker socket into the app container.
* Funnel publishes only `/live` and `/signup` on 443, opened by the operator; never the admin on 9443.
* A merge or release never deploys; `ctc-manager deploy` runs only when the operator asks.

## Language

* **Communication:** German
* **Documentation, Code, Comments, and UI Texts:** English

## Constraints

* **Test Coverage:** Minimum 82% line coverage must be maintained.
* **Flyway:** Do not change the existing V1 migration; only new V2+ migrations.
* **Profiles:** Auth only for `prod`/`docker`; `dev`/`local` remains without auth.
* **OSIV:** Remains enabled — only use `@EntityGraph` annotations for optimization.
* **Backward Compatibility:** No breaking changes to existing URLs/endpoints.
* **Playwright:** Remains a compile-scope dependency (Runtime usage for graphics).

## Commands

```bash
# Start Dev Mode
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev

# Dev Mode with GT7 demo data (cars, tracks, images)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev,demo

# Local feedback for the changed behavior
./scripts/test-feedback.py unit PickDeadlinePolicyTest

# Full local verification only when explicitly requested or resource-qualified
# Complete routine verification belongs in CI on the shared Box.
./scripts/test-feedback.py full

# OpenRewrite: preview recipe-driven refactoring (no file changes)
./mvnw -Prewrite rewrite:dryRun

# OpenRewrite: apply recipes to source files in place
./mvnw -Prewrite rewrite:run

# Open Coverage Report
open target/site/jacoco/index.html

# Local with MariaDB
./mvnw spring-boot:run -Dspring-boot.run.profiles=local

# Install Playwright Chromium (for Team Card generation + E2E tests)
./mvnw exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"

# Docker: Local environment (App + MariaDB)
docker compose up --build -d
docker compose down

# Docker: Build image only
docker compose build

# Docker: Production (external DB, configure .env)
docker compose -f docker-compose.prod.yml up -d
```

## Spring Profiles

* `dev` — H2 In-Memory, Port 9090 (Development, Testing)
* `dev,demo` — Same as `dev`, imports all GT7 cars and tracks (with images) on startup for manual testing.
* `local` — Local MariaDB, Port 9091
* `docker` — MariaDB within the Docker network (Host `db`), Port 8080
* `prod` — Cloud DB (Environment Variables)
* `sim` — Only with `docker` for the matchday simulation under `sim/`; see `.claude/rules/discord.md`.
* `recovery-check` — Used by the recovery tooling; forces `OutboundPolicy` off and activates authenticated prod behavior.

## Architectural Principles

* **Core Value:** Architectural Consistency: All controllers delegate to services, exception handling is centralized, and the production environment is secured.
* **Keep Controllers Thin:** Controllers are only responsible for HTTP handling (receiving requests, calling services, filling models/redirects/flash attributes). No business logic or direct repository access in controllers. Business logic belongs in service classes (`domain.service` or `admin.service`). `ControllerBoundaryTest` rejects a repository field in any controller.
* **DTOs instead of Entities in Controllers:** Always bind form inputs (POST/save) via Form DTOs (`admin.dto`), never JPA entities directly via `@ModelAttribute` — protection against Mass Assignment. For template display (GET), entities may be passed to the model (OSIV is active).
* **No Fallback Calculations:** If derived data is missing, do not implement workarounds in templates or controllers. Instead, analyze the data model and service architecture and fix the root cause — data must be written consistently in the correct place.
* **Keep Thymeleaf Templates Lean:** No complex logic (SpEL expressions, collection projections, nested conditions) in templates. Calculations and data preparation belong in the service — templates are for presentation only.
* **No Inline Styles on Buttons:** Instead of `style="..."` on `.btn` elements, always use CSS classes from `admin.css` (`btn-xs`, `btn-sm`, `btn-lg`, `btn-tab`). When refactoring inline styles to CSS classes, always check JavaScript that sets `element.className = '...'` — the new classes must be added there as well.
* **Isolate Test Data Completely:** E2E test data in `TestDataService` must use separate entities with a test prefix (e.g., `T-ALF`, `Test_Alpha_1`, `Test-Season 2026`). Never use real teams, drivers, or seasons for automated tests — these collide with manual tests on imported data.
* **Leave the Shared Test Database Unchanged:** `SharedDatabaseGuard` fails every Spring test class that leaves added, removed or changed rows in the shared `dev` database. Use `@Transactional`, or `TestHelper.created()` with `deleteCreated()` in `@AfterEach`; see `.planning/codebase/TESTING.md`.

* **Tag Tests by Category (`@Tag`):** Surefire/Failsafe routing is `@Tag`-based, not filename-based. Every new test class MUST be tagged: `@Tag("integration")` for `*IT.java` (Spring-context ITs), `@Tag("e2e")` for Playwright tests in `org.ctc.e2e.*`. Plain unit tests stay untagged. `@Nested` inner classes inherit their parent's tag. See `.planning/codebase/TESTING.md` "Test Categorization (`@Tag`)" for the full convention. An untagged `*IT.java` will silently run in Surefire under the wrong fork config and may race on shared state. Discovery still follows the runner filename patterns: integration tests use `*IT.java`; an `integration` tag alone does not make a `*Test.java` class discoverable by Failsafe.
* **RaceLineup is Source of Truth:** For driver-team assignments (especially sub-teams), always prioritize `RaceLineup`; use `SeasonDriver` only as a fallback for seasons without races.
* **Score Aggregation on Result Save:** After every `raceRepository.save(race)` that wrote results (controller, import, or service), call `scoringService.aggregateMatchScores(race)`. Standings depend on aggregated scores on `Match`/`PlayoffMatchup` — never recompute in templates or controllers.
* **Data Audit Mirrors Write Rules:** `DataAuditService` (`/admin/data-audit`) reports historical records that break a consistency rule. It must stay read-only (`@Transactional(readOnly = true)`, no saving service calls). When a write path gains a new consistency rule, add the matching audit check with a synthetic fixture in `DataAuditServiceIT`.
* **Spring-Native over JDK-Built-In:** In this Spring Boot stack, prefer Spring abstractions over JDK-only equivalents: `RestClient` (not `java.net.http.HttpClient`), `MultipartBodyBuilder`, `ClientHttpRequestInterceptor`. Auto-config, observability hooks, and bean lifecycle are already wired — do not build parallel wrappers. JDK `HttpClient` is acceptable only outside Spring context (e.g., standalone CLI tools).
* **Grep All Usages Before Refactor:** Before renaming/changing a method, repository call, or pattern, `grep -rn` the entire `src/` for the symbol AND for structurally similar copies (e.g., `getSeasonDrivers().stream()`-style patterns). Phase plans must include an explicit "audit all usages" task — files_modified lists from planners regularly miss copies.
* **Do Not Modify Flyway Migrations:** Existing `V*__*.sql` files must never be changed after release (Flyway checks checksums). Schema changes must always be a new migration file: `V{N}__{short_description}.sql` (snake_case, English). Maintain H2 + MariaDB compatibility.
* **Classification constraints:** Use connection-independent CASE membership checks in H2/MariaDB migrations. Test valid and invalid values from a new connection after migration finishes. V25 repairs the released car metadata checks without changing V23.

## OSIV (Open Session in View)

Deliberately enabled (`spring.jpa.open-in-view=true`). The Hibernate session remains open until the end of the HTTP request so that Thymeleaf can render lazy-loaded fields. This is appropriate for this admin application using server-side rendering — no lazy-init workarounds in controllers are necessary.

## Development Approach

* **TDD (Test-Driven Development):** Write tests first, then implementation. Red → Green → Refactor.
* **BDD (Behavior-Driven Development):** Playwright E2E tests describe expected behavior from the user's perspective.
* **Test Naming (Given-When-Then):** All test methods follow the BDD pattern:
  * Method name: `givenContext_whenAction_thenExpectedResult()`
  * Body: `// given` / `// when` / `// then` comments for structuring.
  * For simple tests without preconditions: `whenAction_thenResult()` is allowed.
  * For exception tests: `// when / then` combined for `assertThatThrownBy`.
* **Feature Sequence:** Unit Tests → Implementation → Integration Tests → E2E Tests.
* Use Superpowers skill `superpowers:test-driven-development`.
* **Visual Verification with `playwright-cli`:** For UI changes (templates, CSS), always use `playwright-cli` to verify results visually. Start the dev server (`./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`), then inspect affected pages with `playwright-cli open http://localhost:9090/...` (Desktop + Mobile). Skill: `/playwright-cli`.
* **Screenshots go to `.screenshots/`:** `playwright-cli screenshot --filename=.screenshots/<name>.png`. The folder is `.gitignore`'d. Never let screenshots land in the repo root.

### Build & Test Discipline

* **CI-first on the shared Box:** Owner instruction of 2026-11-07 supersedes routine local full-build requirements. Run bounded focused checks locally and use the complete reviewed exact-head CI inventory, coverage and security gates for finalization. Do not start another full Box build automatically, including after a rebase or small fix. A separate CPU/RAM-limit setup is being installed; do not change or work around it. A local full run requires an explicit owner request or an agreed resource-qualified environment.
* **Clean Maven Build is the Source of Truth.** IDE caches (VS Code Java Language Server / Eclipse JDT, IntelliJ `out/`) are NOT a legitimate truth source. If `./mvnw verify` reports a compile error, the first diagnostic step is always `./mvnw clean test-compile` — never edit source first. The string `"Unresolved compilation problem"` in Maven output is an Eclipse JDT signature (NOT javac) and means stale cache until proven otherwise.
* **Always `./mvnw clean verify -Pe2e` for full runs.** Never `./mvnw verify` without `clean` — stale `target/` artifacts (JDT bytecode, `jacoco.exec`, surefire-reports) produce spurious failures and skewed coverage. The recompile costs ~10s; a false-positive Failsafe rerun costs 7+ minutes.
* **No Skip Flags, No Direct Plugin Goals.** Forbidden: `-DskipTests`, `-Dsurefire.skip=true`, `failsafe:integration-test` standalone, `mvn surefire:test` separately. Use standard Maven lifecycles for selected checks. The complete CI aggregate is authoritative for merge verification; selected local reports alone cannot certify a release.
* **Functional tests stay enabled.** Repair broken fixtures or application behavior instead of disabling tests to obtain green builds. Keep manually invoked artifact generators outside normal test discovery and document their explicit command.
* **Test startup rendering:** Normal dev startup keeps `app.seed.generate-site=true`. Surefire, Failsafe and E2E JVMs set false to avoid incidental full-site rendering at every context start, preserving fixture seeding, guest validation and every explicit generation assertion. Keep `ContextLoadCountListener` per-PID initialization and actual default-cache counters in `target/test-perf/`, uploaded with CI reports; never infer container startups from source declarations or change cache/fork size without measurements. See `docs/test-startup-overhead.md`.
* **Targeted Tests during TDD-Red/Green:** Prefer `scripts/test-feedback.py` with the smallest relevant selector. Integration/browser checks require explicit associated `--unit` tests and use one test fork, as do focused unit checks. Use lightweight script fixtures directly for script-only edits. Keep database/browser scenarios in complete CI; run a focused local one only when needed to diagnose the changed behavior.
* **End-of-Phase Verification:** Expose committed work and pending checks in draft PRs, finish code/security review and fixes, then require complete green exact-head CI against the current base before ready/merge. All discovered cases, the 82% line gate, SpotBugs, FindSecBugs, CodeQL and Docker/native checks remain required. Do not add a routine local full build on the Box. Record focused local scope and interrupted work honestly; an aborted run is never passing evidence. See `docs/local-verification.md`.
* **Local feedback resources:** The helper serializes cooperating invocations per host, requests bounded Maven/test heaps, archives stale reports and records actual scope/source and requested budgets. Manual Maven commands bypass that lock; do not run heavy JVM/container/browser checks concurrently on a saturated host. Run within the normal execution context so installed resource limits apply; never launch separate services/scopes to escape them. An interrupted run must fail and stop its own Maven children. Never terminate unrelated projects or reset owner data.
* **No Flaky Dismissal.** If a test that was green in the previous phase's VERIFICATION.md fails now, it is a REGRESSION caused by current changes — never "pre-existing flaky" or "out of scope" or "backlog". "Flaky" is only valid after a repeated-run-without-own-changes (`git stash` + isolated run) shows inconsistency. "Pre-existing" only after a pre-phase commit shows the same failure. Until proven, investigate immediately.
* **Entity Refactoring Order:** Big entity changes (removing/moving fields) break `DevDataSeeder`/`TestDataService` first — that blocks all `@SpringBootTest`. Always: (1) update seeders, (2) add transitional convenience methods on entities, (3) refactor callers incrementally via TDD.
* **WireMock is not Real-API Coverage.** Any regex/payload/URL-pattern change in external-API code (e.g., Discord) requires a separate unit/IT test pinning the **production** format — not the WireMock-friendly one. WireMock stubs must use query-param assertions (`withQueryParam(...)`), not just `urlPathEqualTo`. For auto-post hooks: never `@MockitoBean` the post service in transactional ITs — the real Spring `@Transactional` proxy must run, or transaction-propagation bugs hide. DB constraints (Unique, FK, Check) need IT against H2/MariaDB, not mocked repositories. See memory `feedback_wiremock_vs_real_api.md` for the five Phase-95 bugs that drove this rule.

## Code Coverage (JaCoCo)

* **Minimum:** documented in `pom.xml` (currently 82% line coverage).
* **Report:** `target/site/jacoco/index.html` after running `./mvnw verify`.
* **CI:** Automatic PR comment with coverage via `madrapps/jacoco-report`.
* **Adjusting Threshold:** Measure first (`jacoco.csv`), then set the minimum — never guess optimistically.
* **Excluded from coverage:** Playwright-dependent graphic services and renderers, test/demo seeders and the application class, listed in the JaCoCo `excludes` of `pom.xml`. Runtime Playwright cannot run under JaCoCo instrumentation; a new Playwright-dependent renderer goes into that list.
* **Controller-Test Fixture:** Use `TestHelper.createFullSeasonFixture()` for controller tests that need complex seed data; do not roll bespoke fixtures.

## Git Workflow

* **Default Branch:** `master`
* **Tooling:** `gh` CLI for all GitHub operations (PRs, Issues, etc.).
* **Branching:** Create a separate branch for every feature/fix.
  * Naming: `feature/<short-description>` or `fix/<short-description>`.
  * Always fetch before branching: `git fetch origin && git checkout -b <branch> origin/master`.
  * Never branch from a local `master` that may be behind remote.
* **Pull Requests:** Always merge changes via PRs into `master`; no direct pushes.
  * `gh pr create --assignee jegr78` to create (always assign to jegr78).
  * `gh pr merge --squash --subject "<type>(<scope>): <description> (#<PR>)"` — the squash subject MUST be a Conventional Commit (`feat:`, `fix:`, `chore:`, etc.), otherwise `scripts/ci/release-version.sh` computes no release. PR title alone is NOT enough.
  * After merge, clean up local branch: `git switch master && git pull && git branch -d <branch>`.
* **No Local Git Tags.** Never run `git tag -a v…` or `git push origin v…`. The release CI workflow tags after merge — a pre-pushed tag collides with the CI tag and breaks the merge CI run. Cleanup if an accidental tag landed: `git push --delete origin <tag>` AND `git tag -d <tag>` (both, otherwise the next push resurrects it).
* **Sequential PR Merges & Rebase.** When dependent PRs squash-merge in sequence, later branches need `git fetch origin && git rebase origin/master` before merge. Push with `--force-with-lease`, never `--force`. Prefer branching all PRs from master (no inter-PR dependency) when possible.
* **Commits:** English Conventional Commits. Full type list (feat/fix/docs/chore/refactor/test/style/perf/ci + `BREAKING CHANGE` footer) and format spec live in [`.gitmessage`](.gitmessage) — Single Source of Truth, also serves as IDE commit-dialog template. Activate locally once via `git config commit.template .gitmessage` so IntelliJ / VS Code / `git commit` (no `-m`) pre-fill the cheat-sheet. Squash-merge subjects MUST follow the same format — PR title alone does NOT trigger a release.
* **Before PR:**
    1. Run bounded relevant local feedback checks; require the complete exact-head CI aggregate before merge.
    2. Perform a code review of your own changes (`superpowers:code-reviewer`).
    3. Fix found issues and re-test.
* **After PR:**
    1. Check CI build: `gh run list --branch <branch>` / `gh run view <run-id>`.
    2. In case of CI failure: Analyze logs (`gh run view --log-failed`), fix, and push.
    3. PR may only be merged once CI is green.

## Subagents

* **Model Selection:** Implementation subagents must use `model: "opus"` or at least `model: "sonnet"`. Haiku is ONLY for read-only tasks (reviews, research). Never for code changes.
* **Branch Protection:** Every writing subagent prompt names the working branch and forbids `git stash`, `git checkout`, `git reset` and branch switching. This applies to read-only researcher agents too, because one once switched branches during a web fetch. After a subagent returns, check `git branch --show-current` and `git diff --stat`; undo stray changes through the stash-snapshot procedure, never with `git reset --hard`.
* **No File Clobber on Shared Files.** When a subagent edits a shared file (e.g. `admin.css`, `application.yml`, large templates), its prompt says: "APPEND your new content after existing content; do NOT rewrite or replace existing sections." Spot-check the size (`wc -l`) afterwards; a single rewrite once lost 73 CSS classes.

## Decisions and approvals

* **Frustration ≠ Approval.** An open `AskUserQuestion` stays open until the user explicitly clicks an option. Frustration replies, vague follow-ups, or topic-changes are NEVER auto-approve. If the user's answer doesn't directly address the question, re-ask with clearer wording — do not pick a default path. Never collapse two threads ("user is frustrated about speed" + "visual checkpoint open") into one ("auto-approve and go faster").
* **Architecture-Decision vs. Process-Gate.** Architecture decisions (multiple OK answers, reversible, low blast-radius): pick a sensible default with a one-line rationale in commit/SUMMARY, no `AskUserQuestion`. Process gates (visual approval, destructive op, plan-scope violation): ALWAYS block with `AskUserQuestion`, never default.

## recovery integration contract

* `OutboundPolicy` guards Discord transport, Google SDK access, GT7/YouTube reads and remote file
  downloads. Existing auto-post callbacks also stop before publication work. New external callers
  must obey that policy. `recovery-check` always forces it off and activates authenticated prod
  behavior. Keep production-shaped credential/startup tests and the transport guard independent.
* Graphics use preinstalled Playwright browsers. `SandboxedHtmlRenderer` disables automatic browser
  downloads before creating the driver, in addition to its existing page-level network restrictions.

## References

* Design Spec: `docs/superpowers/specs/2026-03-26-ctc-manager-design.md`
* Scoring/Legs Spec: `docs/superpowers/specs/2026-03-29-scoring-legs-design.md`
* Release Management Spec: `docs/superpowers/specs/2026-04-03-release-management-design.md`
* Architecture: `.planning/codebase/ARCHITECTURE.md`
* Conventions: `.planning/codebase/CONVENTIONS.md`
* Stack: `.planning/codebase/STACK.md`
* Structure: `.planning/codebase/STRUCTURE.md`
* Testing: `.planning/codebase/TESTING.md`
* SAST Acceptance: `docs/security/sast-acceptance.md`
* SAST Workflow: `.github/workflows/codeql.yml`
* Orchestrator Memory: Claude Code's auto-memory `MEMORY.md` (project-scoped; lives outside the repo). Subagents do not read it, so hand-carry relevant entries into their prompts.

---

## Configuration

* **Profile-specific:** `application-{dev,local,docker,prod,sim,recovery-check}.yml`
* **Prod Env Vars:** `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `GOOGLE_CALENDAR_ID`
* **Google Credentials:** `google.sheets.credentials-path` (default: `google-credentials.json`)
* **Upload Dir:** `app.upload-dir` (default: `data/dev/uploads`)
* **Public Site URL:** `ctc.site.public-base-url` (env `CTC_SITE_PUBLIC_BASE_URL`, `prod` default: the GitHub Pages URL) for links outside the site, such as `/stats` embeds; unset means no links.
* **Public Calendar:** `ctc.site.calendar.ics-url` (env `CTC_SITE_CALENDAR_ICS_URL`) names the public ICS feed behind the site's `calendar.html`; an empty value or `ctc.site.calendar.enabled=false` disables the page and its navigation link.
* **Live scoring:** `ctc.live.public-base-url` (env `CTC_LIVE_PUBLIC_BASE_URL`, the Funnel origin without port) builds shared `/live/<token>` links; unset uses the admin request origin. `ctc.live.trusted-proxies` (env `CTC_LIVE_TRUSTED_PROXIES`, default `127.0.0.1/32,::1/128`) names the peers whose `X-Forwarded-For` the limits of `/live` and `/signup` trust.
* **Team signups:** `ctc.signup.public-base-url` (env `CTC_SIGNUP_PUBLIC_BASE_URL`) is the public address through which the website reaches `/signup`, without it `signup.html` and its link do not exist; `ctc.signup.discord-invite-url` (env `CTC_SIGNUP_DISCORD_INVITE_URL`) is the invitation it shows. Browsers may call `/signup` only from the origin of `ctc.site.public-base-url`.
* **Async timeout:** `spring.mvc.async.request-timeout` is 30 minutes in every profile, because the backup export (`StreamingResponseBody`, the only async endpoint) writes large archives for minutes; `BackupControllerIT` pins it.
* **Backup Dirs:** `app.backup.staging-dir`, `app.backup.import-backups-dir` (default: `data/<profile>/…`)
* **Backup size:** `app.backup.max-archive-size` (default 4 GB) caps every archive the app writes, receives or restores; multipart uploads stay at 100 MB.

## CI/CD

* **Push/PR to `master`:** Build, Tests, Playwright E2E, JaCoCo Coverage PR comment.
* **Push `docs/site/**`:** GitHub Pages Deployment.
* **Docker:** Multi-stage Dockerfile (JDK build, JRE runtime), non-root user `ctc`. Health checks live in the Compose files (`/actuator/health`, in `deploy/compose.yaml` on management port 8081).
* **Release, CI partitions, deployment and host rules:** `.claude/rules/deploy-ops.md`.

---

## Conventions

### Naming Patterns

* **Layers:** `org.ctc.domain.model`, `org.ctc.domain.repository`, `org.ctc.domain.service`, `org.ctc.admin.controller`, `org.ctc.admin.dto`, `org.ctc.admin.service`.
* **Entities:** Singular nouns, PascalCase (`Season`, `RaceScoring`).
* **Repositories:** `{Entity}Repository` — Services: `{Domain}Service`.
* **Controllers:** `{Entity}Controller` — DTOs: `{Entity}Form` (form), `{Entity}Dto` (display).
* **Methods:** camelCase, verb-first (`calculatePoints()`).
* **Booleans:** `isSubTeam()`, `isActive()`.
* **DB:** Plural snake_case tables (`seasons`), snake_case columns (`created_at`).

### Lombok Usage

* **Entities:** `@Getter @Setter @NoArgsConstructor`, `@ToString(exclude = ...)`, extend `BaseEntity`.
* **Services/Controllers:** `@RequiredArgsConstructor` (constructor injection via `final`), `@Slf4j`.
* **Annotation Order:** On Spring components use `@Slf4j @Component @RequiredArgsConstructor` (alphabetical — `@Slf4j` first).

### Controller & DTO Patterns

* Form DTOs with `@Valid` + `BindingResult`, entities directly in GET (OSIV active).
* Flash attributes: `"successMessage"` / `"errorMessage"`.

### Logging

* `log.info()` for state changes, `log.debug()` for calculations.
* Always use parameterized `{}` format.

### CSS Guidelines

* Use CSS classes from `admin.css` instead of inline styles: `btn-xs`, `btn-sm`, etc.
* CTC uses black, white and readable grey surfaces. Admin actions and focus states use yellow (`#ffdd00`). The public website uses yellow for active tabs, section markers, points, the leader's rank, main buttons and hover borders. Team colours appear there as edges, strips and light gradients, always through `TeamLooks`.
* Use Conthrax for branding and public page mastheads. Admin headings, controls and data use the system sans-serif font. Keep tabular figures in tables and scoring inputs.

### No Comment Pollution

* **Default: no comments.** Code is self-explanatory via naming.
* **Hard-banned in source files (Java, SQL migrations, Thymeleaf templates, YAML, tests):**
  * Phase / Plan / Task / UAT / Wave references (e.g. `Phase 94 V11 UAT-04 follow-up:`, `Plan-94-04 fix:`, `// Wave 2 closeout`). They rot — use git history and PR descriptions instead.
  * File-header comment blocks restating what the file does or repeating conventions (e.g. `Compatible with H2 + MariaDB`, `DO NOT mutate this file after release`). Conventions belong here in CLAUDE.md once, not in every file.
  * `Added for X`, `used by Y`, `called from Z` cross-references — they are greppable.
  * Multi-line Javadoc on obvious getters/setters or one-line methods.
* **Allowed (rare):** single-line comments for non-obvious WHY — hidden constraints, subtle invariants, or workarounds for a specific external bug.
* **When refactoring, remove pollution from touched files.** Do not preserve it "to stay consistent with the file's existing style" — that calcifies the anti-pattern.
* **Applies equally to subagents.** Every subagent prompt that writes code must reference this rule.

### Quality gates

* `./mvnw verify` runs Checkstyle (unused/redundant imports fail in `validate`), SpotBugs with find-sec-bugs and the JaCoCo gate. CodeQL runs in CI. Suppressions need a rationale and a matching row in `docs/security/sast-acceptance.md`; details in `.claude/rules/quality-gates.md`.

### Documentation Maintenance

* **Every feature release updates three places:** `CLAUDE.md` (project-internal conventions), `README.md` (public-facing overview), and the GitHub Wiki (user-facing docs). Feature commits that touch behavior, commands, or configuration must consider all three. The repo CLAUDE.md alone is insufficient.

### Shell Quoting & GitHub CLI

* **zsh interprets `[]` as a glob.** `gh api -F field[]=value` produces `zsh: no matches found` and the command silently doesn't run. Preferred: pass JSON via stdin heredoc — `gh api -X PUT repos/... --input - <<'EOF' { "..." } EOF`. Fallback: single-quote the entire value (`-F 'contexts[]=build'`) or escape (`\[\]`) or `noglob gh api ...`. This applies to any CLI with bracket-array syntax (`hub`, `curl --data-urlencode`).

