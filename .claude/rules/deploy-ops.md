---
paths:
  - "deploy/**"
  - ".github/**"
  - "scripts/**"
  - "Dockerfile"
  - "docker-compose*.yml"
  - "pom.xml"
  - "renovate.json"
  - "docs/deployment/**"
  - "docs/operations/**"
---

# Deployment, recovery, CI and dependencies

* **Local Compose ports:** The root development Compose file binds app and database ports to loopback. Remote development access requires an explicit port-binding override and individual credentials.
* Keep `mariadb.version` and the direct connector version reference in `pom.xml` so Renovate can
  update runtime driver security fixes independently of Spring Boot. The runtime artifact regression
  check accepts later majors and rejects the known vulnerable connector versions.
* Recovery tooling lives under `deploy/lib/`. `runtime.py` assembles the shared Compose context;
  sealed units contain no executable recovery tools. Read `deploy/guides/recovery.md` before changing
  capture, probe ownership, restore or integration-resumption semantics. `storageGeneration` is a
  permanent volume prefix; never create a new generation. Run `bash deploy/tests/recovery.sh` plus
  native MariaDB qualification for affected runtime paths.
  `deploy/tests/native_files.py` exercises private mode-0700 directory restoration and actual
  filesystem-flush failures against the built Docker image. Keep the final data flush under the
  application owner; the extraction helper retains only `CHOWN` capability.
* `deploy/lib/rollout.py` holds `deploy`, `restore`, `backup` and the host-file install. A deploy
  stops the app, writes an update unit and rolls back by itself on any later failure: a changed `flyway_schema_history` or database image restores the unit in place, otherwise it
  switches back. Integrations stay paused while the release starts and after any rollback or
  restore; a failed update unit only restarts the previous release and changes no setting.
  Only the app's exit codes 0 and 143 count as a clean stop before a capture; `OOMKilled` says nothing
  about the app, because Docker also sets it when a child such as ffmpeg was killed.
  `SIGTERM` raises `KeyboardInterrupt` in every operation, so cleanup belongs in `finally`; wrap a
  repeatable Docker step of a cleanup in `recovery.finish`, because the signal also kills its client. `restore` compares the unit's `installationId` with the configured one and makes every
  image of the release's Compose file local before its first deletion; a local image needs no registry, so a
  rollback works offline. Run `bash deploy/tests/rollout.sh`. See `docs/adr/0001-in-place-deploy.md`.
* **Container Paths:** `docker` and `prod` set all four paths below the `ctc-data` volume (`/app/data/{uploads,site,backup-staging,import-backups}`). The uploads directory must not be a mount root and must share a volume with the recovery archives, because restore renames it; no backup directory may lie inside the served upload tree. `ContainerStoragePathsTest` enforces all three.
* **Release:** `release.yml` runs after each completed `CI` or `CodeQL SAST` run of a master push. `scripts/ci/release-version.sh` derives the version from the conventional commits since the last tag (breaking major, `feat` minor, `fix`/`perf`/`chore(deps)` patch, anything else no release). The job builds with `-DskipTests`, because CI tested the same commit, and commits nothing to `master`. The GitHub release stays a draft until its deployment bundle is uploaded, so `deploy latest` never sees a release without bundle. `scripts/ci/release-gate.sh` releases the revision only when its latest `ci.yml` and `codeql.yml` push runs succeeded, including the jobs `build-and-test`, `dockerfile-noble-pin-guard`, `docker-build` and `Analyze (java-kotlin)`, and master has not moved past it. It reads workflow runs, not check runs, because any workflow token with `checks: write` can forge a check run. CodeQL therefore analyzes every master push. On a push the `changes` job of `ci.yml` classifies the paths changed since the last release (`scripts/ci/change-base.sh`), not since the previous push, so a docs-only push never releases code whose own CI was cancelled or failed. A rerun of a failed check triggers the release again. GitHub's API can lag behind the run that triggered the release: it lists the run as unfinished, with its earlier attempt, not at all, or with an unfinished job. The gate reads again for up to five minutes and then fails visibly instead of skipping. A skipped or failed release starts by hand with `gh workflow run release.yml -f sha=<commit>` and the same gate. A run that stopped after the tag push resumes and creates only the missing parts. `scripts/ci/release-plan.sh` reuses an existing release or image only when it belongs to the same revision: it deletes an unpublished draft of an earlier master revision, rebuilds an image whose `org.opencontainers.image.revision` label differs and stops on any other foreign release. `ReleaseScriptsTest` covers the gate, `scripts/ci/change-base.sh`, `scripts/ci/release-version.sh` and `scripts/ci/release-plan.sh`.
* Recipe fixtures must remain independent of live host port 9092. Mock the port probe only inside the fixture interpreter and retain its exact loopback-address and refusal-before-Compose assertions. Never disable the production port guard for tests.
* `deploy/tests/acceptance.sh` runs all existing deployment fixture suites through `DeploymentScriptsTest`. Keep the aggregate fixture-only. Runtime acceptance and operator procedures live in `docs/deployment/acceptance.md` and `deploy/guides/operations.md`.
* The dedicated rootless Docker unit uses notify readiness, child notifications, mixed termination and no inherited stop timeout. Do not signal Docker and its helpers together or force an early database shutdown.
* The shared Box supplies home LAN DNS through Pi-hole. Routine CTC deployment and testing must not reboot it. Record CTC-only restarts separately from actual host boot evidence.
* `deploy/ctc-manager --directory PATH deploy|backup|restore|resume-integrations|doctor|status|up|stop|publish-site|backup-pin|backup-unpin|backup-pins` (`maintenance` is an alias of `backup`) operates the dedicated rootless stack. `deploy` installs `~/.local/bin/ctc-manager`, which fixes `--directory /srv/ctc-manager`, plus the systemd and phpMyAdmin units from `deploy/systemd` and `deploy/phpmyadmin`.
* Keep installation configuration as private JSON, never source it as shell code. The configured socket must belong to the current user inside its private runtime directory, normally `/run/user/<uid>/`; reject links, non-sockets, rootful Docker and missing memory enforcement.
* `deploy/compose.yaml` uses authenticated prod, pinned image digests, loopback 9092, no SQL host port and persistent data/log/database volumes. Keep `MARIADB_AUTO_UPGRADE` on `db`, otherwise a new MariaDB version runs on the old system tables. Actuator moves to management port 8081 (loopback 9190); only there is `/actuator/prometheus` anonymous, and the app port keeps anonymous `/livez` and `/readyz`. `db-exporter` (loopback 9191) reaches MariaDB through the shared socket volume and never joins the database network; `db-exporter-account` recreates its read-only `mysql`@`localhost` account with `unix_socket` authentication on every start, and the exporter runs as uid 999; it needs no secret. A new release must render with the previous release's `compose_spec` environment, because the running release drives the deploy. A networkless helper copies private Google credentials into an app-readable read-only volume.
* Every Compose file runs `app` with `init: true`. Java as PID 1 never reaps the Chromium processes that outlive their parent; `docker-init` does and passes the app's exit code on.
* Deployment mutations share `.ctc-manager.lock`; there is no operation journal. Never remove an ambiguous stale lock or target unrelated projects/ports/volumes.
* `scripts/ci/deployment-bundle.py` creates and validates release material. Extend its exact inventory when adding deployment runtime files. `DeploymentScriptsTest` runs the behavioral recipe/archive tests through Maven. Include deploy changes in CI path detection.
* Renovate permits daily updates without a time window or PR throttling and explicitly enables major proposals, including Docker. Major PRs have no dashboard approval gate and are not automerged; existing patch automerge still requires repository checks.
* Renovate updates the Maven wrapper only through `maven-wrapper.properties`; its run with `only-script` regenerates `mvnw` and `mvnw.cmd`. `MavenWrapperVersionTest` fails when that run did not happen. Keep `distributionSha256Sum`, because Renovate maintains this checksum and not the SHA-512 one.
* GitHub vulnerability alerts stay enabled. Renovate OSV alerts and dashboard summaries supplement them for direct Maven dependencies. Hosted Renovate scheduling is controlled by the service; repository schedules cannot force its run frequency.
* Production database references must remain version-and-digest discoverable by Renovate while deployment archives use immutable canonical image identities.
* `.github/workflows/dependency-security.yml` submits the resolved transitive Maven graph daily at 01:30 UTC and on relevant trusted master pushes. Keep its write-scoped submission job off pull-request triggers and retain the action commit pin with an updatable version comment.
* Host setup defaults to read-only checks. Run `deploy/setup-host.sh --apply --backup-uuid UUID` from verified operator-owned source, never a CTC-writable helper as host root. Keep privileged native operations limited to the dedicated user/path roots, linger/user service and Serve 9443. Preserve every unrelated Serve/Funnel route. Neither setup nor `deploy` opens or removes the public routes `/live` and `/signup`; `deploy/guides/operations.md` holds the order of steps for the signups.
* Reject subordinate mappings that overlap other allocated ranges or actual host UIDs/GIDs, including numeric CTC owner entries. Keep host memory and expected backup UUID checks fail-closed.
* Release inventories may grow, but verification must still accept complete supported earlier inventories and reject partial additions. Package host setup, its unit/helper and guide together.
* The nightly `backup` stays local and uses the existing lock and complete recovery proof.
  Keep two daily stands, the first successful stand of the newest Berlin calendar month and the
  three newest `recovery-update-*` units. Use one daily backup service/timer and local journal errors. No off-host requirement, alert hook or
  Discord delivery belongs to the backup. External Box monitoring may only read the loopback
  health/metrics (9190) and MariaDB exporter (9191) ports.
* **CI partition contract:** `prepare-tests` discovers the canonical JUnit inventory and shares exact compiled classes. Four core groups, three MariaDB groups and two browser groups own disjoint roots; all unit tests run in `core-1`. The matrix in `ci.yml` and `GROUPS` in `test-partitions.py` name the same groups. Per-run execution events, fresh XML and coverage receipts must cover every planned node and match commit/tree/bytecode/run, so `gh run rerun --failed` can repeat a single group. `build-and-test` requires every expected code worker, merges all nine execution files and runs the unchanged 82%/SpotBugs/FindSecBugs verification. The complete CI aggregate replaces routine full local verification on the shared Box; an individual phase profile never certifies completion. Preserve docs-only success, fail-closed path detection, independent Docker/recovery/CodeQL and the trusted release aggregate. New tests enter the discovered plan automatically; update measured duration data only from complete reports. See `docs/ci-partitions.md`.
* **CI system packages:** `.github/actions/system-packages` installs ffmpeg and the packages of Chromium from a cache keyed by the runner image; only Chromium is installed, no other browser. Never call `apt-get` or `install --with-deps` in a test group.
* **Maven cache:** The first CI job saves the shared Maven cache, and a saved key never changes. It therefore runs `scripts/ci/warm-maven-cache.sh` after a cache miss, which loads the plugins of all phases. Without it every test job loads them from Maven Central, which rejects shared runners with HTTP 429. All jobs, the release job included, use the same `cache-dependency-path`.
* **Browser cache inputs:** Resolve actual Playwright/driver/driver-bundle metadata, require one pinned matching release and include OS/release/architecture in exact cache keys. Keep the Chromium caches of CI and release separate, without incompatible restore prefixes. Browser preinstallation still precedes tests. Docker browser installation/smoke mounts only dependency JARs before the final app COPY, retaining Noble pins, nonroot user, runtime permissions/entrypoint and native recovery checks. Record cold/warm/invalidation evidence and cumulative initiative timings in `docs/browser-build-cache.md`.
* **Backup pins:** `backup-pin`/`backup-unpin` record units in `state/backup-pins.json` with their manifest hash under the installation lock. Retention never deletes a pinned unit; a missing or changed pin stops pruning and fails `doctor` with `pinned-backup-missing`.
