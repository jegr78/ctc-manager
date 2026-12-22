#!/usr/bin/env python3
import datetime as dt
import json
import math
import os
from pathlib import Path
import re
import shutil
import sys
import time
import uuid
from zoneinfo import ZoneInfo

from config import atomic_json, private_path
from recovery import NativeRuntime, capture, read_json, restore_check, sha256, validate_unit

UNIT_ROOT = Path('/mnt/backup/ctc-manager/units')
UPDATE_PREFIX = 'recovery-update-'
UPDATE_UNITS_KEPT = 3
PARTIAL_PREFIX = '.partial-'


def evidence(root):
    path = root / 'state/backups.json'
    return read_json(private_path(path)) if path.exists() else {'format': 1}


def save(root, value):
    atomic_json(private_path(root / 'state', directory=True) / 'backups.json', value)


def pins(root):
    path = root / 'state/backup-pins.json'
    value = read_json(private_path(path)) if path.exists() else {'format': 1, 'pins': {}}
    if value.get('format') != 1 or not isinstance(value.get('pins'), dict):
        raise ValueError('backup pin file is invalid')
    return value


def set_pin(runtime, destination, name, pinned, *, now=None):
    """Pins or unpins a verified unit of this installation; retention never deletes a pinned unit."""
    if not isinstance(name, str) or not re.fullmatch(r'recovery-[a-zA-Z0-9-]+', name):
        raise ValueError('backup unit name required')
    runtime.check_destination(destination)
    value = pins(runtime.root)
    if pinned:
        units = unit_inventory(runtime, destination)
        if destination / name not in units:
            raise ValueError('backup unit not found')
        value['pins'][name] = {'pinnedAt': time.time() if now is None else now,
                               'manifestSha256': sha256(destination / name / 'manifest.json')}
    elif value['pins'].pop(name, None) is None:
        raise ValueError('backup unit is not pinned')
    atomic_json(private_path(runtime.root / 'state', directory=True) / 'backup-pins.json', value)
    return sorted(value['pins'])


def missing_pins(runtime, destination):
    return sorted(name for name, pin in pins(runtime.root)['pins'].items()
                  if not (destination / name / 'manifest.json').is_file()
                  or sha256(destination / name / 'manifest.json') != pin.get('manifestSha256'))


def unit_inventory(runtime, destination):
    private_path(destination, directory=True)
    units = {}
    for path in destination.iterdir():
        if path.name.startswith(PARTIAL_PREFIX):
            continue
        if not re.fullmatch(r'recovery-[a-zA-Z0-9-]+', path.name):
            raise ValueError('unknown backup entry; reconcile before pruning')
        manifest = validate_unit(path)
        if manifest['installationId'] != runtime.config.get('installationId'):
            raise ValueError('backup installation identity mismatch')
        units[path] = manifest
    return units


def retention_plan(runtime, destination, state, now):
    if state.get('lastAttempt', {}).get('stage') != 'completed':
        raise ValueError('latest backup failed or is incomplete; pruning forbidden')
    units = unit_inventory(runtime, destination)
    local, proof = state.get('local', {}), state.get('proof', {})
    latest = Path(local.get('unit', ''))
    if (latest not in units or local.get('manifestSha256') != sha256(latest / 'manifest.json')
            or proof.get('unit') != str(latest) or proof.get('manifestSha256') != local.get('manifestSha256')):
        raise ValueError('last verified backup is missing or its proof changed')
    everything = sorted(units, key=lambda p: (units[p]['createdAt'], p.name), reverse=True)
    updates = [path for path in everything if path.name.startswith(UPDATE_PREFIX)]
    ordered = [path for path in everything if path not in updates]
    dates = {}
    for path in everything:
        stamp = dt.datetime.strptime(units[path]['createdAt'], '%Y-%m-%dT%H:%M:%SZ').replace(tzinfo=dt.timezone.utc)
        if stamp.timestamp() > now + 60:
            raise ValueError('future backup timestamp')
        dates[path] = stamp.astimezone(ZoneInfo('Europe/Berlin'))
    if missing_pins(runtime, destination):
        raise ValueError('a pinned backup is missing or changed; pruning forbidden')
    pinned = {destination / name for name in pins(runtime.root)['pins']}
    keep, daily = {latest, *updates[:UPDATE_UNITS_KEPT], *pinned}, set()
    for path in ordered:
        day = dates[path].date()
        if day not in daily and len(daily) < 2:
            daily.add(day)
            keep.add(path)
    if ordered:
        month = (dates[ordered[0]].year, dates[ordered[0]].month)
        keep.add(next(path for path in reversed(ordered) if (dates[path].year, dates[path].month) == month))
    return [path for path in everything if path not in keep]


def prune(runtime, destination, *, dry_run=False, now=None):
    runtime.check_destination(destination)
    timestamp = time.time() if now is None else now
    plan = retention_plan(runtime, destination, evidence(runtime.root), timestamp)
    if not dry_run:
        if retention_plan(runtime, destination, evidence(runtime.root), timestamp) != plan:
            raise ValueError('retention plan changed before deletion')
        # An interrupted deletion must not leave a damaged unit, which would block pruning.
        for path in plan:
            path.rename(path.with_name(PARTIAL_PREFIX + path.name))
        # The installation lock admits no running capture, so every partial directory is a leftover.
        for path in sorted(destination.glob(PARTIAL_PREFIX + '*')):
            shutil.rmtree(path)
    return plan


def proof_matches(proof, unit, manifest):
    return (proof.get('status') == 'passed' and proof.get('unitId') == manifest['id']
            and proof.get('manifestSha256') == sha256(unit / 'manifest.json')
            and proof.get('outboundEnabled') is False and proof.get('credentialsVerified') is True
            and proof.get('hostPorts') == [])


def run_backup(runtime, destination, *, capture_unit=capture, prove_unit=restore_check, now=None):
    identity = runtime.config.get('installationId')
    try:
        if not isinstance(identity, str) or str(uuid.UUID(identity)) != identity:
            raise ValueError()
    except (ValueError, TypeError, AttributeError):
        raise ValueError('canonical installation identity required; create the initial backup first') from None
    def stamp():
        return time.time() if now is None else now
    previous = evidence(runtime.root)
    state = {key: previous[key] for key in ['local', 'proof'] if key in previous}
    state.update(format=1, installationId=identity, lastAttempt={'stage': 'running', 'time': stamp()})
    save(runtime.root, state)
    stage = 'mount-failed'
    try:
        runtime.check_destination(destination)
        stage = 'capture-failed'
        unit = Path(capture_unit(runtime, destination))
        manifest = validate_unit(unit)
        if unit.parent != destination or manifest['installationId'] != identity:
            raise ValueError('captured backup identity mismatch')
        state['local'] = {'completedAt': stamp(), 'unit': str(unit),
                          'manifestSha256': sha256(unit / 'manifest.json'), 'appImage': manifest['appImage']}
        state['lastAttempt'] = {'stage': 'proving', 'time': stamp()}
        save(runtime.root, state)
        stage = 'proof-failed'
        proof = prove_unit(runtime, unit)
        if not proof_matches(proof, unit, manifest):
            raise ValueError('restore proof identity mismatch')
        state['proof'] = {'completedAt': stamp(), 'unit': str(unit), 'manifestSha256': sha256(unit / 'manifest.json')}
        state['lastAttempt'] = {'stage': 'completed', 'time': stamp()}
        save(runtime.root, state)
        stage = 'retention-failed'
        prune(runtime, destination, now=stamp())
        return state
    except KeyboardInterrupt:
        state['lastAttempt'] = {'stage': 'interrupted', 'time': stamp()}
        save(runtime.root, state)
        raise
    except Exception:
        state['lastAttempt'] = {'stage': stage, 'time': stamp()}
        save(runtime.root, state)
        raise ValueError(stage + '; inspect local backup evidence') from None


def freshness(state, now):
    issues = []
    for field in ['local', 'proof']:
        timestamp = state.get(field, {}).get('completedAt')
        if type(timestamp) not in [int, float] or not math.isfinite(timestamp) or timestamp > now + 60:
            issues.append(field + ('-missing' if timestamp is None else '-invalid'))
        elif now - timestamp > 30 * 3600:
            issues.append(field + '-stale')
    if state.get('lastAttempt', {}).get('stage') != 'completed':
        issues.append('last-attempt-failed')
    return issues


def main():
    import argparse
    parser = argparse.ArgumentParser(allow_abbrev=False)
    parser.add_argument('--directory', required=True)
    parser.add_argument('--deploy-root')
    parser.add_argument('operation', choices=['doctor', 'pin', 'unpin', 'pins'])
    parser.add_argument('unit', nargs='?')
    args = parser.parse_args()
    os.umask(0o077)
    root = private_path(Path(args.directory), directory=True)
    if args.operation != 'doctor':
        runtime = NativeRuntime(root, (root / 'current').resolve())
        if args.operation == 'pins':
            print(json.dumps({'pinned': sorted(pins(root)['pins']), 'missing': missing_pins(runtime, UNIT_ROOT)}))
        else:
            print(json.dumps({'pinned': set_pin(runtime, UNIT_ROOT, args.unit, args.operation == 'pin')}))
        return
    issues = freshness(evidence(root), time.time())
    try:
        runtime = NativeRuntime(root, (root / 'current').resolve())
        runtime.check_destination(UNIT_ROOT)
    except (OSError, ValueError):
        issues.append('backup-mount-unavailable')
    if not issues:
        try:
            if missing_pins(runtime, UNIT_ROOT):
                issues.append('pinned-backup-missing')
            else:
                retention_plan(runtime, UNIT_ROOT, evidence(root), time.time())
        except (OSError, ValueError):
            issues.append('backup-verification-failed')
    print(json.dumps({'backupStatus': 'incomplete' if issues else 'ready', 'issues': issues}))
    if issues:
        raise ValueError('backup readiness incomplete')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, KeyError, TypeError, json.JSONDecodeError) as error:
        sys.exit('CTC backup: ' + str(error))
