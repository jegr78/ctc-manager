# Recovery units and restore

A recovery unit contains the application database, all of `/app/data`, the installation configuration, environment, Google credentials and both database passwords. Treat the whole directory as secret material. The application ZIP import/export stays separate.

## units

Nightly `backup` writes `recovery-*` units with an isolated restore proof. `deploy` writes `recovery-update-*` units right before it switches releases; those carry no proof. Both live under `/mnt/backup/ctc-manager/units` and use the same format. A failed proof keeps its reason in `state/recovery-checks/<run>/result.json` below the installation, beside the logs of its two containers.

Capture refuses a missing or different backup device and needs 3 GiB free. It stops the app, waits for a clean exit, checks the selected database, storage and image identities and rejects other containers on the database network or volumes. MariaDB keeps running. The dump includes application tables, routines, events and triggers, without system users. Every artifact is private and checksummed. A unit appears only after a validated, flushed staging directory is renamed. A failed or interrupted capture removes its staging directory.

## restore

```sh
~/.local/bin/ctc-manager restore --unit /mnt/backup/ctc-manager/units/<unit>
```

The command stops phpMyAdmin while it runs, validates the unit and needs the release that wrote it under `/srv/ctc-manager/releases`. It refuses a unit whose `installationId` differs from the configured one; an installation without a configured ID accepts any unit. It then checks that every image of that release's stack is local, including the metrics exporter, and pulls a missing one, for up to 15 minutes each. If a check or a pull fails, the running installation stays as it is. Only then it stops the app, removes the database and data volumes, copies the unit's secrets to the configured paths, points `current` at that release with integrations paused, imports the dump, restores the files and starts the stack. It waits for health and starts phpMyAdmin again if it ran.

Restore works in place. The current database is gone afterwards, so take a fresh `backup` first if the current state might still matter. The unit's `secrets/app.env` replaces the current one as well: environment changes made after the unit was written, such as switching on site publication or the Discord bot, are reverted. Re-apply them before resuming integrations. A unit written by a release without `lib/rollout.py`, such as 1.51.0, needs `--legacy-release` in addition.

Runtime restoration accepts the supported Basic, Discord and Google environment keys and fixes database, profile, JVM and storage settings. It does not execute backed-up JVM agents or external configuration files.

## resume integrations

Integrations stay paused after a restore or a deploy rollback. Review pending external work, old Discord references and any other running instance first. Recovery never replays deliveries. The command refuses with "not paused" when there is nothing to resume.

To pause integrations by hand, for example before a historical import, set `"outboundPaused": true` in `config/installation.json` and run `ctc-manager up`. Compose recreates only the app with outbound calls switched off; the database keeps running. Resume with the command above.

```sh
~/.local/bin/ctc-manager resume-integrations --confirm <installation-id>
```

The installation ID is in `/srv/ctc-manager/config/installation.json`.

## failures

`SIGTERM`, for example from `systemctl --user stop ctc-manager-backup.service`, interrupts `backup` and `restore` in order. An interrupted `backup` starts the app again, removes the proof containers and volumes, records the attempt as `interrupted` and starts phpMyAdmin again. An interrupted `restore` can leave the stack stopped with empty volumes; run it again.

A command that was killed leaves its lock for inspection. Check the lock owner, child processes and container state before removing it. Do not remove a lock based only on a PID that could have been reused. A failed capture leaves no unit and restores the prior app state. A killed capture or an interrupted retention run can leave a `.partial-*` directory below `units/`, with a dump and copied secrets. Units, pins and `doctor` ignore it, and the next complete `backup` deletes it. To remove it earlier, delete it while no `ctc-manager` command runs. Diagnostics stay under `state/`.

Checksums prove integrity and release provenance, not who sent a unit. Accept units only from owner-controlled backup storage.
