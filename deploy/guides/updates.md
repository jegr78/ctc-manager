# Deploying a release

A merge to `master` creates a release when the commits since the last tag contain a `feat`, `fix`, `perf`, `chore(deps)` or breaking change. A release never reaches the box by itself. The operator deploys it:

```sh
~/.local/bin/ctc-manager deploy [VERSION|latest]
```

Run it as `ctc-manager` on the box, for example `ssh cachyos-ctc ~/.local/bin/ctc-manager deploy 1.53.0`. Read the release notes on GitHub first.

## before the first release with the MariaDB exporter

The running release drives the deploy and pulls only the app and database images before it stops the app. Pull the exporter image first as `ctc-manager`, otherwise a registry failure surfaces only at the start and the deploy rolls back:

```sh
docker pull prom/mysqld-exporter:v0.21.0@sha256:afad0c59a154fea24ca5ea0e6f95f2b0b168601b111266963dc8a347715b5318
```

The first start recreates the database container once because it gains the socket volume. Actuator health then answers on 127.0.0.1:9190; the app port keeps `/livez` and `/readyz`. Move external health probes before the deploy or silence them for its duration.

A rollback to an earlier release leaves `db-exporter` running as an orphan. It cannot reach the recreated database and reports `mysql_up 0`. Remove it with `docker rm -f ctc-manager-db-exporter-1` after the rollback.

## MariaDB system tables

`MARIADB_AUTO_UPGRADE` lets the database container upgrade its system tables when the image has a newer major or minor version than the data volume. The image runs a temporary server without network, writes a compressed backup `system_mysql_backup_*` of the old system tables into the database volume and runs `mariadb-upgrade --upgrade-system-tables`. The container is unhealthy until that is done. Its health check gives up after about 130 seconds, so a slower upgrade fails the deploy, which then restores the update unit because the database image changed.

The first deploy with this setting recreates the database container once and also makes up an upgrade that an earlier release skipped. In that case the image is unchanged, so a rollback does not restore the update unit by itself and keeps the database volume. That is fine after a finished upgrade. A stop waits up to two minutes for a running one, then kills it, which can leave the system tables half upgraded. If the deploy fails and the database log shows `Starting mariadb-upgrade` without `Finished mariadb-upgrade`, restore the update unit the deploy just wrote:

```sh
~/.local/bin/ctc-manager restore --unit /mnt/backup/ctc-manager/units/recovery-update-...
```

Read the log before the rollback recreates the container, for example with `docker logs -f ctc-manager-db-1` in a second session. When in doubt, restore the unit; it holds the state right before the deploy.

After such a deploy, look for the upgrade in the database log as `ctc-manager` and run `ctc-manager backup` to prove dump and restore:

```sh
docker logs ctc-manager-db-1 2>&1 | grep -i upgrade
```

## steps

The command holds the installation lock and waits up to 16 minutes for a running backup.

1. It checks the backup device, downloads bundle and checksum from the GitHub release in `jegr78/ctc-manager`, verifies both and extracts the bundle to `/srv/ctc-manager/releases/VERSION`.
2. It refuses a version that is not newer than the running one, a source older than `minimumSourceVersion` in the new `upgrade.json`, an app image with a different UID and, without `--allow-database-upgrade`, a different MariaDB major version. It pulls the pinned images.
3. It records `flyway_schema_history`, stops phpMyAdmin if it runs, stops the app and writes an update unit `recovery-update-*` to `/mnt/backup/ctc-manager/units`.
4. It pauses outbound integrations, points `installation.json` and `current` at the new release and starts it. Flyway migrates during startup.
5. Once Compose reports the stack healthy within 180 seconds, it installs the release's systemd units, the phpMyAdmin unit and `~/.local/bin/ctc-manager`, reloads the user manager and restores the previous `outboundPaused` value.
6. It starts phpMyAdmin again if it ran before and deletes the state of the generation era.
7. After success, it removes unused app images identified by immutable digests in verified installed release records. The current app image, the immediately previous release image and every image referenced by any running or stopped container survive. Database images, phpMyAdmin, unrecorded images, mutable/local tags and shared image aliases are left alone. A digest reference repeated in `RepoTags` is treated as immutable only when it exactly matches the same image's `RepoDigests`. Deletion unlinks only the authorized digest references and uses `--no-prune`, preserving concurrent local tags and unrecorded parent images. Inspection uncertainty skips cleanup; a failed removal is logged and does not fail or roll back the deploy. Rollback drills remove no images.

The previous release stays available for an immediate rollback without a registry pull. Restoring an older recovery unit can require pulling its pinned image again; `restore` does that before it deletes anything. Image cleanup does not remove release records, recovery units, volumes, build cache or unrelated daemon resources.

A failure in steps 1 or 2 changes nothing. If the update unit in step 3 cannot be written, the command starts the previous release again and leaves the integrations as they were. From step 4 on it rolls back by itself. If the Flyway history or the database image changed, it restores the update unit in place, otherwise it starts the previous release on the unchanged database. Host files installed in step 5 return to their previous content. Integrations stay paused after a rollback until `resume-integrations`.

If the rollback fails too, the app stays stopped and the error names the recovery command:

```sh
~/.local/bin/ctc-manager restore --unit /mnt/backup/ctc-manager/units/recovery-update-...
```

Ctrl-C and `SIGTERM` reach the rollback. `SIGHUP` is ignored, so a dropped SSH session does not interrupt it. Docker output goes to `/srv/ctc-manager/state/deploy.log`.

## rollback drill

```sh
~/.local/bin/ctc-manager deploy VERSION --drill-rollback
```

The drill runs every step with the running version, then treats health as failed and restores the update unit it just wrote. It proves rollback and in-place restore on the box. Because nothing unknown happened, it then restores the previous `outboundPaused` value.

## first switch from 1.51.0

Release 1.51.0 has no `deploy`. Its backup drop-ins restart phpMyAdmin after the nightly run, so do not run the first switch between 03:30 and 04:30. Run the new launcher once by hand as `ctc-manager`:

```sh
V=1.53.0
work=$(mktemp -d) && cd "$work"
base=https://github.com/jegr78/ctc-manager/releases/download/v$V
curl -fsSLO "$base/ctc-manager-deployment-$V.tar.gz"
curl -fsSLO "$base/ctc-manager-deployment-$V.tar.gz.sha256"
sha256sum -c "ctc-manager-deployment-$V.tar.gz.sha256"
tar -xzf "ctc-manager-deployment-$V.tar.gz"
"./ctc-manager-deployment-$V/ctc-manager" --directory /srv/ctc-manager deploy "$V"
```

The deploy downloads and verifies the release again into `releases/$V`, so the scratch copy only supplies the code. Remove `$work` afterwards. A rollback during this first deploy returns to 1.51.0 with its units and keeps the legacy state. If that rollback fails too, the error names `releases/$V/ctc-manager --directory /srv/ctc-manager restore --unit UNIT --legacy-release`, because 1.51.0 has no in-place restore and the home launcher does not exist yet. After success, every later update is the single command.
