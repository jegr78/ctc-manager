# Local backups

The dedicated `ctc-manager` user stores complete recovery units with database, files, configuration and credentials under `/mnt/backup/ctc-manager/units` on the recorded backup device. No restic repository, remote credentials, webhook or backup configuration file is needed.

One daily user service runs at 03:45 Europe/Berlin with up to 15 minutes of random delay. It stops the app briefly, so do not run imports or other admin work between 03:30 and 04:30. `Persistent=true` catches up a missed run. The unit orders itself after the site publisher. The shared installation lock prevents overlap with deploy and restore; `backup` waits up to 16 minutes for it.

## commands

```sh
~/.local/bin/ctc-manager backup
~/.local/bin/ctc-manager doctor
~/.local/bin/ctc-manager backup-pins
~/.local/bin/ctc-manager backup-pin recovery-<id>
~/.local/bin/ctc-manager backup-unpin recovery-<id>
```

`backup` stops phpMyAdmin if it runs, briefly stops the app, writes a unit, restores the prior app state, proves the unit in an isolated restore and then prunes. It starts phpMyAdmin again afterwards, also after a failure or an interruption. The proof checks table counts, Flyway history, files, credentials, authentication and a graphic render without host ports or external network.

## retention

Pruning keeps the newest unit, the newest unit on each of two distinct Berlin days, the first unit of the newest Berlin month and the three newest update units `recovery-update-*`. A monthly stand can also be one of the daily stands. Pinned units are always kept; pin the unit taken before a historical import or another large change and unpin it once it is no longer needed. `state/backup-pins.json` records each pin with its manifest hash; a missing or changed pinned unit stops pruning and makes `doctor` report `pinned-backup-missing`. Failed capture or proof, unknown or corrupt units stop pruning. A `.partial-*` leftover of a killed or interrupted run does not; pruning deletes it. Never delete release material here.

`state/backups.json` records the last completion, its proof and the last attempt. `doctor` reports missing or stale evidence after 30 hours and checks the expected backup device. Failures return nonzero and stay in the local systemd journal. There is no alarm service.

## timer

`deploy` installs `ctc-manager-backup.service` and `ctc-manager-backup.timer` from the running release, but it does not enable the timer. Enable it once as the dedicated user:

```sh
systemctl --user daemon-reload
systemctl --user enable --now ctc-manager-backup.timer
```

Check the timer and the last run with:

```sh
systemctl --user list-timers ctc-manager-backup.timer
journalctl --user -u ctc-manager-backup.service
```

For a restore, see [recovery.md](recovery.md).
