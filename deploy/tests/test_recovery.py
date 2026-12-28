import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'deploy/lib'))
import recovery


class RecoveryUnitTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.unit = Path(self.temp.name).resolve() / 'unit'
        self.unit.mkdir(mode=0o700)
        self.write_tar([('uploads/logo.png', b'fixture graphic', tarfile.REGTYPE)])
        for name, value in {
            'database.sql': b'CREATE TABLE fixture(id INT); INSERT INTO fixture VALUES(7);',
            'installation.json': b'{}', 'app.env': b'PRIVATE_FIXTURE=do-not-print\nSPRING_SECURITY_USER_NAME=owner\nSPRING_SECURITY_USER_PASSWORD=private-fixture\n',
            'db-password': b'private-fixture', 'db-root-password': b'private-root',
            'google.json': b'{"private_key":"fixture"}', 'release.json': b'{}',
        }.items():
            self.private_write(name, value)
        self.manifest = {
            'format': 1, 'id': 'b3b63f3e-9e4f-4eb9-b7cf-1917cc22e90b',
            'installationId': '8975b8e1-c388-4893-8832-039eb8d439cd',
            'createdAt': '2026-11-01T00:00:00Z', 'releaseVersion': '1.22.0',
            'appImage': 'ghcr.io/jegr78/ctc-manager@sha256:' + 'a' * 64,
            'databaseImage': 'mariadb@sha256:' + 'b' * 64,
            'databaseVersion': '13.0.2-MariaDB',
            'schemaHistory': [{'rank': 1, 'version': '1', 'checksum': 123}],
            'records': {'fixture': 1}, 'files': {},
        }
        self.private_write('installation.json', json.dumps({'format': 1, 'project': 'ctc-manager',
            'installationId': self.manifest['installationId'], 'appImage': self.manifest['appImage'],
            'databaseImage': self.manifest['databaseImage']}).encode())
        self.private_write('release.json', json.dumps({'format': 1, 'version': self.manifest['releaseVersion'],
            'appImage': self.manifest['appImage'], 'databaseImage': self.manifest['databaseImage'],
            'files': {'ctc-manager': hashlib.sha256(b'trusted').hexdigest()}}).encode())
        self.seal()

    def private_write(self, name, value):
        path = self.unit / name
        path.write_bytes(value)
        path.chmod(0o600)

    def write_tar(self, entries):
        path = self.unit / 'data.tar'
        with tarfile.open(path, 'w') as archive:
            for name, content, kind in entries:
                member = tarfile.TarInfo(name)
                member.type = kind
                member.mode = 0o600
                if kind == tarfile.REGTYPE:
                    member.size = len(content)
                    archive.addfile(member, io.BytesIO(content))
                else:
                    member.linkname = '/outside'
                    archive.addfile(member)
        path.chmod(0o600)

    def seal(self):
        self.manifest['files'] = {p.name: {'sha256': hashlib.sha256(p.read_bytes()).hexdigest(), 'bytes': p.stat().st_size}
                                  for p in self.unit.iterdir() if p.name != 'manifest.json'}
        self.private_write('manifest.json', (json.dumps(self.manifest) + '\n').encode())

    def test_complete_unit_preserves_provenance_and_inventory(self):
        result = recovery.validate_unit(self.unit)
        self.assertEqual(self.manifest, result)

    def test_restored_file_inventory_compares_content_and_empty_directories(self):
        self.write_tar([('empty', b'', tarfile.DIRTYPE), ('uploads/logo.png', b'graphic', tarfile.REGTYPE)])
        actual = recovery.data_inventory(self.unit / 'data.tar')
        self.assertEqual({'type': 'directory'}, actual['empty'])
        self.assertEqual({'type': 'file', 'bytes': 7, 'sha256': hashlib.sha256(b'graphic').hexdigest()}, actual['uploads/logo.png'])

    def test_parent_file_collision_refuses_before_extraction(self):
        self.write_tar([('uploads', b'file', tarfile.REGTYPE), ('uploads/a', b'a', tarfile.REGTYPE)])
        self.seal()
        with self.assertRaisesRegex(ValueError, 'archive'):
            recovery.validate_unit(self.unit)

    def test_filesystem_hardlinked_artifact_refuses(self):
        os.link(self.unit / 'app.env', self.unit.parent / 'linked-secret')
        with self.assertRaisesRegex(ValueError, 'link'):
            recovery.validate_unit(self.unit)

    def test_same_size_database_change_refuses_checksum(self):
        original = (self.unit / 'database.sql').read_bytes()
        self.private_write('database.sql', b'X' + original[1:])
        with self.assertRaisesRegex(ValueError, 'checksum'):
            recovery.validate_unit(self.unit)

    def test_artifact_size_metadata_must_match_actual_file(self):
        self.manifest['files']['database.sql']['bytes'] += 1
        self.private_write('manifest.json', json.dumps(self.manifest).encode())
        with self.assertRaisesRegex(ValueError, 'size'):
            recovery.validate_unit(self.unit)

    def test_modified_database_refuses_before_import(self):
        self.private_write('database.sql', b'corrupt')
        with self.assertRaisesRegex(ValueError, 'checksum|size'):
            recovery.validate_unit(self.unit)

    def test_extra_unit_artifact_refuses_exact_inventory(self):
        self.private_write('unexpected.sh', b'echo unsafe')
        with self.assertRaisesRegex(ValueError, 'inventory'):
            recovery.validate_unit(self.unit)

    def test_incomplete_or_extra_unit_refuses(self):
        for change in ['missing', 'extra']:
            with self.subTest(change=change):
                if change == 'missing':
                    (self.unit / 'google.json').unlink()
                else:
                    self.private_write('unexpected.sh', b'echo unsafe')
                with self.assertRaisesRegex(ValueError, 'inventory'):
                    recovery.validate_unit(self.unit)
                self.private_write('google.json', b'{"private_key":"fixture"}')

    def test_unsafe_archive_types_and_paths_refuse(self):
        for name, kind in [('../outside', tarfile.REGTYPE), ('/outside', tarfile.REGTYPE),
                           ('uploads/link', tarfile.SYMTYPE), ('uploads/hard', tarfile.LNKTYPE),
                           ('uploads/fifo', tarfile.FIFOTYPE), ('uploads/contiguous', tarfile.CONTTYPE), ('uploads/./x', tarfile.REGTYPE)]:
            with self.subTest(name=name, kind=kind):
                self.write_tar([(name, b'x', kind)])
                self.seal()
                with self.assertRaisesRegex(ValueError, 'archive'):
                    recovery.validate_unit(self.unit)

    def test_oversized_extended_header_refuses_before_tarfile_metadata_allocation(self):
        with tarfile.open(self.unit / 'data.tar', 'w', format=tarfile.PAX_FORMAT) as archive:
            member = tarfile.TarInfo('uploads/file')
            member.size = 1
            member.pax_headers = {'comment': 'x' * (128 * 1024)}
            archive.addfile(member, io.BytesIO(b'x'))
        with self.assertRaisesRegex(ValueError, 'archive'):
            recovery.validate_data_archive(self.unit / 'data.tar')

    def test_archive_entry_and_expanded_size_limits_refuse(self):
        from unittest.mock import patch
        self.write_tar([('one', b'1', tarfile.REGTYPE), ('two', b'2', tarfile.REGTYPE)])
        for key in ['MAX_ENTRIES', 'MAX_DATA']:
            with self.subTest(limit=key), patch.object(recovery, key, 1):
                with self.assertRaisesRegex(ValueError, 'archive'):
                    recovery.validate_data_archive(self.unit / 'data.tar')

    def test_raw_archive_header_rejects_unsupported_type(self):
        self.write_tar([('contiguous', b'', tarfile.CONTTYPE)])
        with self.assertRaisesRegex(ValueError, 'archive'):
            recovery.check_tar_headers(self.unit / 'data.tar')

    def test_duplicate_archive_entries_refuse(self):
        self.write_tar([('uploads/a', b'a', tarfile.REGTYPE)] * 2)
        self.seal()
        with self.assertRaisesRegex(ValueError, 'archive'):
            recovery.validate_unit(self.unit)

    def test_symlink_artifact_refuses_even_when_hash_matches(self):
        original = self.unit / 'app.env'
        target = self.unit.parent / 'secret'
        original.rename(target)
        original.symlink_to(target)
        with self.assertRaisesRegex(ValueError, 'symlink|type'):
            recovery.validate_unit(self.unit)

    def test_shared_readable_secret_refuses_without_secret_output(self):
        (self.unit / 'app.env').chmod(0o644)
        with self.assertRaisesRegex(ValueError, 'private') as error:
            recovery.validate_unit(self.unit)
        self.assertNotIn('do-not-print', str(error.exception))

    def test_manifest_does_not_accept_unknown_fields_or_duplicate_keys(self):
        self.manifest['runScript'] = '/tmp/unsafe'
        self.seal()
        with self.assertRaisesRegex(ValueError, 'manifest'):
            recovery.validate_unit(self.unit)
        self.private_write('manifest.json', b'{"format":1,"format":2}')
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            recovery.validate_unit(self.unit)

    def test_resealed_source_provenance_mismatch_refuses(self):
        source = json.loads((self.unit / 'release.json').read_text())
        source['appImage'] = 'ghcr.io/jegr78/ctc-manager@sha256:' + 'c' * 64
        self.private_write('release.json', json.dumps(source).encode())
        self.seal()
        with self.assertRaisesRegex(ValueError, 'provenance'):
            recovery.validate_unit(self.unit)

    def test_source_identity_and_schema_must_be_explicit(self):
        for key, invalid in [('installationId', 'source'), ('appImage', 'app:latest'),
                             ('releaseVersion', 'latest'), ('schemaHistory', []),
                             ('records', {'bad;DROP DATABASE ctcdb': 0})]:
            with self.subTest(key=key):
                saved = self.manifest[key]
                self.manifest[key] = invalid
                self.seal()
                with self.assertRaisesRegex(ValueError, 'manifest'):
                    recovery.validate_unit(self.unit)
                self.manifest[key] = saved


if __name__ == '__main__':
    unittest.main()

class InstalledReleaseTest(unittest.TestCase):
    def test_changed_installed_tool_is_rejected_before_execution(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'ctc-manager').write_text('trusted')
            manifest = {'format': 1, 'version': '1.22.0',
                        'appImage': 'ghcr.io/jegr78/ctc-manager@sha256:' + 'a' * 64,
                        'databaseImage': 'mariadb@sha256:' + 'b' * 64,
                        'files': {'ctc-manager': hashlib.sha256(b'trusted').hexdigest()}}
            (root / 'manifest.json').write_text(json.dumps(manifest))
            (root / 'ctc-manager').write_text('changed')
            with self.assertRaisesRegex(ValueError, 'checksum'):
                recovery.installed_release(root)

class CaptureTest(unittest.TestCase):
    def setUp(self):
        fixture = RecoveryUnitTest()
        fixture.setUp()
        self.addCleanup(fixture.temp.cleanup)
        self.destination = fixture.unit.parent / 'backups'
        self.destination.mkdir(mode=0o700)
        self.runtime = CaptureRuntime(fixture)

    def test_completed_capture_restores_original_running_state(self):
        unit = recovery.capture(self.runtime, self.destination)
        self.assertTrue(self.runtime.running)
        self.assertEqual(['stopped'], self.runtime.capture_states)
        self.assertEqual(1, len(list(self.destination.iterdir())))
        self.assertEqual('13.0.2-MariaDB', recovery.validate_unit(unit)['databaseVersion'])
        self.assertEqual(b'private-fixture', (unit / 'db-password').read_bytes())

    def test_invalid_exported_archive_is_never_published(self):
        self.runtime.fixture.write_tar([('uploads/link', b'', tarfile.SYMTYPE)])
        with self.assertRaisesRegex(ValueError, 'archive'):
            recovery.capture(self.runtime, self.destination)
        self.assertTrue(self.runtime.running)
        self.assertFalse(any(p.name.startswith('recovery-') for p in self.destination.iterdir()))

    def test_native_export_streams_data_without_container_log(self):
        from unittest.mock import Mock, patch
        # given
        class DataStreamed(Exception):
            pass
        calls = []
        def docker(arguments, **kwargs):
            calls.append(arguments)
            if arguments[0] == 'run':
                raise DataStreamed()
            return b''
        native = object.__new__(recovery.NativeRuntime)
        native.assert_no_other_writers = Mock()
        native.is_app_running = Mock(return_value=False)
        native.database_metadata = Mock(return_value={})
        native.docker = docker
        native.root = self.destination
        native.deploy_root = self.destination
        native.config = {'appImage': 'image'}
        native.db = {'Id': 'db'}
        # when
        with patch('runtime.compose_spec', return_value=(None, {'CTC_DATA_VOLUME': 'ctc-manager_data'})), \
                self.assertRaises(DataStreamed):
            native.export(self.destination)
        # then
        run = next(call for call in calls if call[0] == 'run')
        self.assertEqual('none', run[run.index('--log-driver') + 1],
                         'the nightly capture must not copy the data volume into the container log')

    def test_originally_stopped_app_remains_stopped(self):
        self.runtime.running = False
        recovery.capture(self.runtime, self.destination)
        self.assertFalse(self.runtime.running)
        self.assertEqual(0, self.runtime.starts)

    def test_failed_capture_restores_app_without_publishing_partial_unit(self):
        self.runtime.failure = 'dump'
        with self.assertRaisesRegex(RuntimeError, 'dump failed'):
            recovery.capture(self.runtime, self.destination)
        self.assertTrue(self.runtime.running)
        self.assertEqual([], list(self.destination.iterdir()), 'a failed capture leaves neither a unit nor copied secrets')

    def test_interrupted_capture_restores_app_and_removes_the_partial_unit(self):
        # given
        def interrupted(staging):
            (staging / 'app.env').write_text('secret')
            raise KeyboardInterrupt()
        self.runtime.export = interrupted
        # when
        with self.assertRaises(KeyboardInterrupt):
            recovery.capture(self.runtime, self.destination)
        # then
        self.assertTrue(self.runtime.running)
        self.assertEqual([], list(self.destination.iterdir()))

    def test_failed_restart_still_removes_the_partial_unit(self):
        # given
        self.runtime.failure = 'dump'
        def failed():
            raise ValueError('start failed')
        self.runtime.start_app = failed
        # when
        with self.assertRaisesRegex(ValueError, 'start failed'):
            recovery.capture(self.runtime, self.destination)
        # then
        self.assertEqual([], list(self.destination.iterdir()))

    def test_interrupted_stop_is_finished_before_the_app_restarts(self):
        # given
        calls = []
        def stop():
            calls.append('stop')
            if len(calls) == 1:
                raise KeyboardInterrupt()
            self.runtime.running = False
        self.runtime.stop_app = stop
        # when
        with self.assertRaises(KeyboardInterrupt):
            recovery.capture(self.runtime, self.destination)
        # then
        self.assertEqual(['stop', 'stop'], calls)
        self.assertEqual(1, self.runtime.starts, 'an app the daemon still stops counts as running and would stay down')

    def test_interrupted_restart_is_repeated(self):
        # given
        start, attempts = self.runtime.start_app, []
        def interrupted():
            attempts.append('start')
            if len(attempts) == 1:
                raise KeyboardInterrupt()
            start()
        self.runtime.start_app = interrupted
        # when
        with self.assertRaises(KeyboardInterrupt):
            recovery.capture(self.runtime, self.destination)
        # then
        self.assertTrue(self.runtime.running, 'a signal during the restart must not leave the app down')

    def test_hold_stopped_mode_never_restarts_between_capture_and_update(self):
        recovery.capture(self.runtime, self.destination, hold_stopped=True)
        self.assertFalse(self.runtime.running)
        self.assertEqual(0, self.runtime.starts)

    def test_missing_or_full_mount_refuses_before_stopping_app(self):
        for problem in ['missing backup mount', 'backup volume full']:
            with self.subTest(problem=problem):
                self.runtime.failure = problem
                with self.assertRaisesRegex(RuntimeError, problem):
                    recovery.capture(self.runtime, self.destination)
                self.assertTrue(self.runtime.running)
                self.assertEqual([], self.runtime.capture_states)

    def test_unexpected_source_writer_refuses_before_capture(self):
        self.runtime.failure = 'unexpected writer'
        with self.assertRaisesRegex(RuntimeError, 'unexpected writer'):
            recovery.capture(self.runtime, self.destination)
        self.assertTrue(self.runtime.running)
        self.assertEqual([], self.runtime.capture_states)


class CaptureRuntime:
    def __init__(self, fixture):
        self.fixture = fixture
        self.running = True
        self.starts = 0
        self.failure = None
        self.capture_states = []

    def check_destination(self, destination):
        if self.failure in ['missing backup mount', 'backup volume full']:
            raise RuntimeError(self.failure)

    def preflight(self):
        if self.failure == 'unexpected writer':
            raise RuntimeError(self.failure)

    def is_app_running(self):
        return self.running

    def stop_app(self):
        self.running = False

    def start_app(self):
        self.starts += 1
        self.running = True

    def export(self, staging):
        import shutil
        self.capture_states.append('running' if self.running else 'stopped')
        if self.failure == 'dump':
            raise RuntimeError('dump failed')
        for name in recovery.ARTIFACTS:
            shutil.copyfile(self.fixture.unit / name, staging / name)
            (staging / name).chmod(0o600)
        return {k:v for k,v in self.fixture.manifest.items() if k not in ['format', 'id', 'createdAt', 'files']}

class BackupDestinationTest(unittest.TestCase):
    def test_missing_mount_refuses_without_falling_back_to_root_disk(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'state').mkdir(mode=0o700)
            receipt = root / 'state/host.json'
            receipt.write_text(json.dumps({'backupUuid': '31d7af2e-b6de-4680-9dfb-692ffb692fc4'}))
            receipt.chmod(0o600)
            runtime = recovery.NativeRuntime.__new__(recovery.NativeRuntime)
            runtime.root = root
            with patch('subprocess.run') as command, patch('shutil.disk_usage') as usage:
                usage.return_value.free = 4 * 1024 ** 3
                command.return_value.stdout = json.dumps({'filesystems': [{'target': '/mnt/backup', 'uuid': '31d7af2e-b6de-4680-9dfb-692ffb692fc4'}]}).encode()
                command.return_value.returncode = 1
                with self.assertRaisesRegex(ValueError, 'mount'):
                    runtime.check_destination(Path('/mnt/backup/ctc-manager'))

    def test_effective_mount_lookup_failure_refuses_even_with_valid_stdout(self):
        from unittest.mock import patch
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'state').mkdir(mode=0o700)
            receipt = root / 'state/host.json'
            expected = '31d7af2e-b6de-4680-9dfb-692ffb692fc4'
            receipt.write_text(json.dumps({'backupUuid': expected}))
            receipt.chmod(0o600)
            runtime = recovery.NativeRuntime.__new__(recovery.NativeRuntime)
            runtime.root = root
            output = json.dumps({'filesystems': [{'target': '/mnt/backup', 'uuid': expected}]}).encode()
            with patch('subprocess.run') as command, patch('shutil.disk_usage') as usage:
                command.side_effect = [SimpleNamespace(returncode=0, stdout=output), SimpleNamespace(returncode=1, stdout=output)]
                usage.return_value.free = 4 * 1024 ** 3
                with self.assertRaisesRegex(ValueError, 'destination device cannot'):
                    runtime.check_destination(Path('/mnt/backup/ctc-manager'))

    def test_destination_outside_ctc_root_refuses_before_mount_lookup(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'state').mkdir(mode=0o700)
            receipt = root / 'state/host.json'
            expected = '31d7af2e-b6de-4680-9dfb-692ffb692fc4'
            receipt.write_text(json.dumps({'backupUuid': expected}))
            receipt.chmod(0o600)
            runtime = recovery.NativeRuntime.__new__(recovery.NativeRuntime)
            runtime.root = root
            with patch('subprocess.run') as command, patch('shutil.disk_usage') as usage:
                command.return_value.returncode = 0
                command.return_value.stdout = json.dumps({'filesystems': [{'target': '/mnt/backup', 'uuid': expected}]}).encode()
                usage.return_value.free = 4 * 1024 ** 3
                with self.assertRaisesRegex(ValueError, 'inside the CTC backup mount'):
                    runtime.check_destination(Path('/mnt/backup/courtside'))
                command.assert_not_called()

    def test_nested_mount_cannot_redirect_backup_to_another_device(self):
        from unittest.mock import patch
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'state').mkdir(mode=0o700)
            receipt = root / 'state/host.json'
            expected = '31d7af2e-b6de-4680-9dfb-692ffb692fc4'
            receipt.write_text(json.dumps({'backupUuid': expected}))
            receipt.chmod(0o600)
            runtime = recovery.NativeRuntime.__new__(recovery.NativeRuntime)
            runtime.root = root
            with patch('subprocess.run') as command, patch('shutil.disk_usage') as usage:
                command.side_effect = [SimpleNamespace(returncode=0, stdout=json.dumps({'filesystems': [{'target': '/mnt/backup', 'uuid': expected}]}).encode()),
                                       SimpleNamespace(returncode=0, stdout=json.dumps({'filesystems': [{'target': '/mnt/backup/ctc-manager/nested', 'uuid': 'another-device'}]}).encode())]
                usage.return_value.free = 4 * 1024 ** 3
                with self.assertRaisesRegex(ValueError, 'destination.*device'):
                    runtime.check_destination(Path('/mnt/backup/ctc-manager/nested'))

    def test_wrong_device_or_full_mount_refuses(self):
        from unittest.mock import patch
        from collections import namedtuple
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'state').mkdir(mode=0o700)
            receipt = root / 'state/host.json'
            receipt.write_text(json.dumps({'backupUuid': '31d7af2e-b6de-4680-9dfb-692ffb692fc4'}))
            receipt.chmod(0o600)
            runtime = recovery.NativeRuntime.__new__(recovery.NativeRuntime)
            runtime.root = root
            for device in ['wrong-device', '31d7af2e-b6de-4680-9dfb-692ffb692fc4']:
                with self.subTest(device=device), patch('subprocess.run') as command, patch('shutil.disk_usage') as usage:
                    command.return_value.returncode = 0
                    from types import SimpleNamespace
                    parent = json.dumps({'filesystems': [{'target': '/mnt/backup', 'uuid': device}]}).encode()
                    actual = json.dumps({'filesystems': [{'target': '/mnt/backup', 'uuid': '31d7af2e-b6de-4680-9dfb-692ffb692fc4'}]}).encode()
                    command.side_effect = [SimpleNamespace(returncode=0, stdout=parent), SimpleNamespace(returncode=0, stdout=actual)]
                    usage.return_value = namedtuple('Usage', 'total used free')(10 * 1024 ** 3, 1, 1 if device.startswith('31d7') else 4 * 1024 ** 3)
                    with self.assertRaisesRegex(ValueError, 'device|space'):
                        runtime.check_destination(Path('/mnt/backup/ctc-manager'))

class ProbeAdmissionTest(unittest.TestCase):
    def test_historical_image_without_policy_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'recovery capability'):
            recovery.admit_recovery_image({'Config': {'Labels': {}}})

    def test_supported_image_has_explicit_capability(self):
        recovery.admit_recovery_image({'Config': {'Labels': {'org.ctc.recovery.version': '1'}}})

    def test_restored_environment_cannot_override_runtime_or_run_code(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'app.env'
            path.write_text('SPRING_SECURITY_USER_NAME=owner\nSPRING_SECURITY_USER_PASSWORD=private-fixture\n'
                            'DISCORD_BOT_TOKEN=real-shaped-token\nGOOGLE_CALENDAR_ID=calendar@example.test\n'
                            'JAVA_TOOL_OPTIONS=-javaagent:/app/data/evil.jar\n'
                            'SPRING_CONFIG_LOCATION=/app/data/evil.yaml\n'
                            'DATABASE_URL=jdbc:mariadb://production/ctcdb\n'
                            'CTC_OUTBOUND_ENABLED=true\n')
            actual = recovery.probe_environment(path, 'new-db-password')
            self.assertEqual('owner', actual['SPRING_SECURITY_USER_NAME'])
            self.assertEqual('private-fixture', actual['SPRING_SECURITY_USER_PASSWORD'])
            self.assertEqual('real-shaped-token', actual['DISCORD_BOT_TOKEN'])
            self.assertEqual('recovery-check', actual['SPRING_PROFILES_ACTIVE'])
            self.assertEqual('false', actual['CTC_OUTBOUND_ENABLED'])
            self.assertEqual('new-db-password', actual['DATABASE_PASSWORD'])
            self.assertEqual('jdbc:mariadb://db:3306/ctcdb?rewriteBatchedStatements=true', actual['DATABASE_URL'])
            self.assertNotIn('javaagent', actual['JAVA_TOOL_OPTIONS'])
            self.assertNotIn('SPRING_CONFIG_LOCATION', actual)

class ProbeIsolationTest(unittest.TestCase):
    def test_probe_specs_have_no_host_ports_or_external_network(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            probe = recovery.Probe(SimpleNamespace(root=root), root, {}, 'sha256:' + 'a' * 64,
                                   'sha256:' + 'b' * 64)
            spec = probe.app_arguments({'SPRING_PROFILES_ACTIVE': 'recovery-check'})
            self.assertNotIn('--publish', spec)
            self.assertNotIn('-p', spec)
            self.assertIn('--read-only', spec)
            self.assertIn('/tmp:rw,exec,nosuid,nodev,size=512m', spec)
            self.assertIn('--cap-drop', spec)
            self.assertIn('ALL', spec)
            self.assertIn(probe.network, spec)
            self.assertIn('org.ctc.recovery.run=' + probe.id, spec)
            self.assertNotIn('/var/run/docker.sock', ' '.join(spec))
            self.assertNotIn('ctc-manager_data', ' '.join(spec))

    def test_cleanup_refuses_resource_without_exact_run_label(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            calls = []
            def docker(arguments, **kwargs):
                calls.append(arguments)
                if arguments[1] == 'ls':
                    return (probe.prefix + '-data\n').encode()
                return json.dumps([{'Labels': {'org.ctc.recovery.run': 'another-run'}}]).encode()
            probe = recovery.Probe(SimpleNamespace(root=root, docker=docker), root, {}, 'sha256:' + 'a' * 64,
                                   'sha256:' + 'b' * 64)
            probe.resources = [('volume', probe.prefix + '-data')]
            with self.assertRaisesRegex(ValueError, 'ownership'):
                probe.cleanup()
            self.assertFalse(any('rm' in call for call in calls))

class RestoreCheckTest(unittest.TestCase):
    def setUp(self):
        from types import SimpleNamespace
        fixture = RecoveryUnitTest()
        fixture.setUp()
        self.addCleanup(fixture.temp.cleanup)
        self.fixture = fixture
        self.calls = []
        def docker(arguments, **kwargs):
            self.calls.append(arguments)
            return json.dumps([{'Id': 'sha256:' + 'a' * 64, 'Config': {'Labels': {}}}]).encode()
        self.runtime = SimpleNamespace(root=fixture.unit.parent, docker=docker,
                                       release=json.loads((fixture.unit / 'release.json').read_text()))

    def test_old_image_refuses_before_any_probe_resources(self):
        with self.assertRaisesRegex(ValueError, 'recovery capability'):
            recovery.restore_check(self.runtime, self.fixture.unit)
        self.assertFalse(any('create' in call or 'run' in call for call in self.calls))

    def test_matching_installed_release_is_required_before_creating_resources(self):
        def supported(arguments, **kwargs):
            self.calls.append(arguments)
            return json.dumps([{'Id': 'sha256:' + 'a' * 64, 'Config': {'Labels': {'org.ctc.recovery.version': '1'}}}]).encode()
        self.runtime.docker = supported
        self.runtime.release['version'] = '1.99.0'
        with self.assertRaisesRegex(ValueError, 'matching installed release'):
            recovery.restore_check(self.runtime, self.fixture.unit)
        self.assertFalse(any('create' in call or 'run' in call for call in self.calls))

    def test_corrupt_unit_refuses_before_any_docker_operation(self):
        self.fixture.private_write('database.sql', b'corrupt')
        with self.assertRaisesRegex(ValueError, 'size|checksum'):
            recovery.restore_check(self.runtime, self.fixture.unit)
        self.assertEqual([], self.calls)

    def test_restored_files_stream_without_container_log(self):
        from unittest.mock import patch
        # given
        self.runtime.docker = lambda arguments, **kwargs: self.calls.append(arguments) or b''
        probe = recovery.Probe(self.runtime, self.fixture.unit, self.fixture.manifest,
                               'sha256:' + 'a' * 64, 'sha256:' + 'b' * 64)
        # when
        with patch.object(recovery, 'data_inventory', return_value={}):
            probe.verify_files()
        # then
        run = next(call for call in self.calls if call[0] == 'run')
        self.assertEqual('none', run[run.index('--log-driver') + 1],
                         'the restore check must not copy the restored files into the container log')

class ProbeCreationOwnershipTest(unittest.TestCase):
    def test_existing_volume_cannot_be_adopted_or_used_by_probe(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            calls = []
            def docker(arguments, **kwargs):
                calls.append(arguments)
                if arguments[:2] == ['network', 'inspect']:
                    return json.dumps([{'Labels': {'org.ctc.recovery.run': probe.id}, 'Internal': True}]).encode()
                if arguments[:2] == ['volume', 'inspect']:
                    return json.dumps([{'Labels': {'org.ctc.recovery.run': 'other-run'}}]).encode()
                return b'created'
            probe = recovery.Probe(SimpleNamespace(root=root, docker=docker), root, {}, 'sha256:' + 'a' * 64,
                                   'sha256:' + 'b' * 64)
            with self.assertRaisesRegex(ValueError, 'ownership'):
                probe.create_resources()
            self.assertFalse(any(call[0] == 'run' for call in calls))

class ProbeCleanupFailureTest(unittest.TestCase):
    def test_missing_failed_container_does_not_leave_owned_database_or_volume(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            calls = []
            def docker(arguments, **kwargs):
                calls.append(arguments)
                if arguments[1] == 'ls':
                    return ('\n'.join([probe.prefix + '-db', probe.prefix + '-data']) + '\n').encode()
                return json.dumps([{'Config': {'Labels': {'org.ctc.recovery.run': probe.id}},
                                    'Labels': {'org.ctc.recovery.run': probe.id}}]).encode()
            probe = recovery.Probe(SimpleNamespace(root=root, docker=docker), root, {}, 'sha256:' + 'a' * 64,
                                   'sha256:' + 'b' * 64)
            probe.resources = [('volume', probe.prefix + '-data'), ('container', probe.prefix + '-db'),
                               ('container', probe.prefix + '-app')]
            probe.cleanup()
            removed = [name for call in calls if 'rm' in call for name in call[-1:]]
            self.assertIn(probe.prefix + '-db', removed)
            self.assertIn(probe.prefix + '-data', removed)
            self.assertNotIn(probe.prefix + '-app', removed)
            self.assertEqual([], probe.resources)

    def test_inspect_failure_does_not_prevent_other_independent_cleanup(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            calls = []
            def docker(arguments, **kwargs):
                calls.append(arguments)
                if arguments[1] == 'ls':
                    return ('\n'.join([probe.prefix + '-db', probe.prefix + '-data']) + '\n').encode()
                if 'inspect' in arguments and arguments[-1].endswith('-db'):
                    raise ValueError('daemon inspection failed')
                return json.dumps([{'Labels': {'org.ctc.recovery.run': probe.id}}]).encode()
            probe = recovery.Probe(SimpleNamespace(root=root, docker=docker), root, {}, 'sha256:' + 'a' * 64,
                                   'sha256:' + 'b' * 64)
            probe.resources = [('volume', probe.prefix + '-data'), ('container', probe.prefix + '-db')]
            with self.assertRaisesRegex(ValueError, 'cleanup'):
                probe.cleanup()
            self.assertIn(['volume', 'rm', probe.prefix + '-data'], calls)
            self.assertEqual([('container', probe.prefix + '-db')], probe.resources)

    def test_cleanup_failure_cannot_leave_passed_result(self):
        from types import SimpleNamespace
        from unittest.mock import Mock
        fixture = RecoveryUnitTest()
        fixture.setUp()
        self.addCleanup(fixture.temp.cleanup)
        runtime = SimpleNamespace(root=fixture.unit.parent, docker=Mock(return_value=b''))
        probe = recovery.Probe(runtime, fixture.unit, fixture.manifest, 'sha256:' + 'a' * 64, 'sha256:' + 'b' * 64)
        for method in ['create_resources', 'wait_database', 'import_database', 'verify_database', 'restore_files', 'verify_files', 'verify_application']:
            setattr(probe, method, Mock())
        probe.database_arguments = Mock(return_value=[])
        probe.app_arguments = Mock(return_value=[])
        probe.verify_graphic = Mock(return_value='fixture')
        probe.cleanup = Mock(side_effect=ValueError('cleanup failed'))
        with self.assertRaisesRegex(ValueError, 'cleanup failed'):
            probe.run()
        result = json.loads((probe.directory / 'result.json').read_text())
        self.assertEqual('failed', result['status'])

    def test_a_failed_proof_names_its_reason(self):
        from types import SimpleNamespace
        from unittest.mock import Mock
        for error, reason in [(ValueError('restored record count differs: teams'), 'restored record count differs: teams'),
                              (KeyError('private value'), 'KeyError')]:
            with self.subTest(reason=reason):
                # given
                fixture = RecoveryUnitTest()
                fixture.setUp()
                self.addCleanup(fixture.temp.cleanup)
                runtime = SimpleNamespace(root=fixture.unit.parent, docker=Mock(return_value=b''))
                probe = recovery.Probe(runtime, fixture.unit, fixture.manifest, 'app', 'db')
                probe.create_resources = Mock(side_effect=error)
                probe.cleanup = Mock()
                # when
                with self.assertRaises(type(error)):
                    probe.run()
                # then
                result = json.loads((probe.directory / 'result.json').read_text())
                self.assertEqual(('failed', reason), (result['status'], result['reason']))

    def test_interrupted_cleanup_is_repeated(self):
        from unittest.mock import Mock
        # given
        fixture = RecoveryUnitTest()
        fixture.setUp()
        self.addCleanup(fixture.temp.cleanup)
        runtime = Mock()
        runtime.root = fixture.unit.parent / 'interrupted'
        runtime.root.mkdir(mode=0o700)
        fixture.private_write('app.env', b'SPRING_SECURITY_USER_NAME=owner\nSPRING_SECURITY_USER_PASSWORD=secret\n')
        probe = recovery.Probe(runtime, fixture.unit, fixture.manifest, 'app', 'db')
        probe.create_resources = Mock(side_effect=ValueError('create failed'))
        probe.cleanup = Mock(side_effect=[KeyboardInterrupt(), None])
        # when
        with self.assertRaises(KeyboardInterrupt):
            probe.run()
        # then
        self.assertEqual(2, probe.cleanup.call_count, 'a signal during the cleanup must not leave production data in probe volumes')


class DataTarStreamTest(unittest.TestCase):
    def test_data_tar_stream_keeps_no_container_log(self):
        # when
        arguments = recovery.data_tar_arguments('ctc-manager_data', 'image')
        # then
        self.assertEqual('none', arguments[arguments.index('--log-driver') + 1],
                         'the tar stream on stdout must not be copied into the container log')
        self.assertLess(arguments.index('--log-driver'), arguments.index('image'))


class SourceRuntimeGuardTest(unittest.TestCase):
    def setUp(self):
        from unittest.mock import Mock
        self.runtime = recovery.NativeRuntime.__new__(recovery.NativeRuntime)
        self.runtime.root = Path('/fixture')
        self.runtime.deploy_root = Path('/release')
        self.runtime.config = {'dockerHost': 'unix:///fixture/socket', 'appImage': 'ghcr.io/jegr78/ctc-manager@sha256:' + 'a' * 64,
                               'databaseImage': 'mariadb@sha256:' + 'b' * 64,
                               **{key: '/fixture/secret' for key in ['appEnvFile', 'databasePasswordFile', 'databaseRootPasswordFile', 'googleCredentialsFile']}}
        self.db = {'Id': 'db', 'State': {'Running': True},
                   'Config': {'Image': self.runtime.config['databaseImage']}, 'Image': 'sha256:database',
                   'Mounts': [{'Destination': '/var/lib/mysql', 'Name': 'ctc-manager_database'}],
                   'NetworkSettings': {'Networks': {'private': {'NetworkID': 'network'}}}}
        self.app = {'Id': 'app', 'State': {'Running': True},
                    'Config': {'Image': self.runtime.config['appImage']}, 'Image': 'sha256:app',
                    'Mounts': [{'Destination': '/app/data', 'Name': 'ctc-manager_data'}]}
        self.runtime.db = self.db
        self.runtime.app = self.app
        self.containers = [self.db, self.app]
        self.network = {'Internal': True, 'Containers': {'db': {}, 'app': {}}}
        self.info = {'SecurityOptions': ['name=rootless'], 'MemoryLimit': True}
        self.runtime.container = Mock(side_effect=lambda role: self.db if role == 'db' else self.app)
        self.runtime.compose = Mock(return_value=b'')
        def docker(arguments, **kwargs):
            if arguments[0] == 'info':
                return json.dumps(self.info).encode()
            if arguments[:2] == ['ps', '--quiet']:
                return ' '.join(c['Id'] for c in self.containers).encode()
            if arguments[0] == 'inspect':
                return json.dumps(self.containers).encode()
            if arguments[:2] == ['image', 'inspect']:
                image = self.db if arguments[-1] == self.runtime.config['databaseImage'] else self.app
                return json.dumps([{'Id': 'sha256:database' if image is self.db else 'sha256:app'}]).encode()
            if arguments[:2] == ['network', 'inspect']:
                return json.dumps([self.network]).encode()
            raise AssertionError(arguments)
        self.runtime.docker = Mock(side_effect=docker)

    def test_exact_running_source_passes_without_starting_any_service(self):
        self.runtime.preflight()
        self.runtime.compose.assert_not_called()

    def test_recovery_can_inspect_running_database_after_app_container_loss(self):
        self.containers = [self.db]
        self.network['Containers'] = {'db': {}}
        self.runtime.preflight(allow_missing_app=True)
        self.assertIsNone(self.runtime.app)
        self.runtime.container.assert_called_once_with('db')
        self.containers.append({'Id': 'foreign', 'Mounts': [{'Name': 'ctc-manager_data'}]})
        with self.assertRaisesRegex(ValueError, 'unexpected writer'):
            self.runtime.preflight(allow_missing_app=True)

    def test_unexpected_volume_writer_refuses(self):
        self.containers.append({'Id': 'foreign', 'Mounts': [{'Name': 'ctc-manager_data'}]})
        with self.assertRaisesRegex(ValueError, 'unexpected writer'):
            self.runtime.preflight()

    def test_unexpected_network_writer_refuses(self):
        self.network['Containers']['foreign'] = {}
        with self.assertRaisesRegex(ValueError, 'unexpected writer'):
            self.runtime.preflight()

    def test_non_private_database_network_refuses(self):
        self.network['Internal'] = False
        with self.assertRaisesRegex(ValueError, 'private database network'):
            self.runtime.preflight()

    def test_wrong_selected_storage_refuses(self):
        self.app['Mounts'][0]['Name'] = 'courtside_data'
        with self.assertRaisesRegex(ValueError, 'storage'):
            self.runtime.preflight()

    def test_wrong_declared_or_actual_image_refuses(self):
        for field in ['Image', 'Config']:
            with self.subTest(field=field):
                previous = self.app[field]
                self.app[field] = 'sha256:foreign' if field == 'Image' else {'Image': 'app:latest'}
                with self.assertRaisesRegex(ValueError, 'immutable release'):
                    self.runtime.preflight()
                self.app[field] = previous

    def test_stopped_database_refuses_without_starting_it(self):
        self.db['State']['Running'] = False
        with self.assertRaisesRegex(ValueError, 'already be running'):
            self.runtime.preflight()
        self.runtime.compose.assert_not_called()

    def test_rootful_or_unlimited_daemon_refuses(self):
        for key, invalid in [('SecurityOptions', []), ('MemoryLimit', False)]:
            with self.subTest(key=key):
                previous = self.info[key]
                self.info[key] = invalid
                with self.assertRaisesRegex(ValueError, 'rootless Docker'):
                    self.runtime.preflight()
                self.info[key] = previous

    def test_forced_or_failed_stop_refuses_capture(self):
        for state in [{'Running': True}, {'Running': False, 'OOMKilled': True, 'ExitCode': 137},
                      *({'Running': False, 'ExitCode': code} for code in [1, 3, 134, 137, 139]),
                      {'Running': False}]:
            with self.subTest(state=state):
                self.app['State'] = state
                with self.assertRaisesRegex(ValueError, 'stop cleanly'):
                    self.runtime.stop_app()

    def test_clean_stop_after_a_killed_child_process_allows_capture(self):
        self.app['State'] = {'Running': False, 'OOMKilled': True, 'ExitCode': 143}
        self.runtime.stop_app()

class IntegrationResumeTest(unittest.TestCase):
    def setUp(self):
        from types import SimpleNamespace
        from unittest.mock import Mock
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name).resolve()
        (root / 'config').mkdir(mode=0o700)
        self.identity = '8975b8e1-c388-4893-8832-039eb8d439cd'
        self.runtime = SimpleNamespace(root=root, config={'installationId': self.identity, 'outboundPaused': True, 'appImage': 'fixture'},
                                       preflight=Mock(), docker=Mock(return_value=json.dumps([{'Config': {'Labels': {'org.ctc.recovery.version': '1'}}}]).encode()), compose=Mock())

    def test_invalid_confirmation_cannot_resume_integrations(self):
        with self.assertRaisesRegex(ValueError, 'confirm the paused installation'):
            recovery.resume_integrations(self.runtime, 'another-installation')
        self.runtime.preflight.assert_not_called()
        self.runtime.compose.assert_not_called()
        self.assertTrue(self.runtime.config['outboundPaused'])

    def test_resume_without_a_pause_says_there_is_nothing_to_resume(self):
        self.runtime.config['outboundPaused'] = False
        with self.assertRaisesRegex(ValueError, 'not paused'):
            recovery.resume_integrations(self.runtime, self.identity)
        self.runtime.compose.assert_not_called()

    def test_explicit_confirmation_recreates_only_the_verified_app(self):
        result = recovery.resume_integrations(self.runtime, self.identity)
        self.assertEqual('integrations-resumed', result['status'])
        self.assertFalse(self.runtime.config['outboundPaused'])
        self.runtime.preflight.assert_called_once()
        self.runtime.compose.assert_called_once_with(['up', '-d', '--wait', '--wait-timeout', '180', 'app'])


class ProbeRuntimeProofTest(unittest.TestCase):
    def test_enabled_policy_or_missing_authentication_cannot_pass(self):
        from types import SimpleNamespace
        from unittest.mock import Mock
        with tempfile.TemporaryDirectory() as directory:
            runtime = SimpleNamespace(root=Path(directory).resolve(), docker=Mock(return_value=b'[{"State":{"Running":true}}]'))
            probe = recovery.Probe(runtime, runtime.root, {}, 'sha256:' + 'a' * 64, 'sha256:' + 'b' * 64)
            for failure in ['policy', 'anonymous', 'authenticated']:
                def curl(path, environment, authenticated=True, data=None):
                    if path == '/actuator/info':
                        return 200, json.dumps({'ctcRecovery': {'version': 1, 'outboundEnabled': failure == 'policy'}}).encode()
                    if path == '/admin/teams' and not authenticated:
                        return (200 if failure == 'anonymous' else 401), b''
                    if path.startswith('/admin/') and failure == 'authenticated':
                        return 403, b''
                    return 200, b''
                probe.curl = curl
                with self.subTest(failure=failure), self.assertRaisesRegex(ValueError, 'policy|authenticated|recovery read'):
                    probe.verify_application({})

class ProbeGraphicTest(unittest.TestCase):
    def test_the_card_page_names_the_season_of_the_team(self):
        from types import SimpleNamespace
        from unittest.mock import Mock
        # given
        team, season = '11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222'
        with tempfile.TemporaryDirectory() as directory:
            runtime = SimpleNamespace(root=Path(directory).resolve(), docker=Mock(return_value=b''))
            probe = recovery.Probe(runtime, runtime.root, {}, 'sha256:' + 'a' * 64, 'sha256:' + 'b' * 64)
        probe.query = Mock(return_value=[team + ' ' + season])
        pages = {'/admin/tools/team-cards?seasonId=' + season: (200, b'<input name="_csrf" value="token">'),
                 '/admin/tools/team-cards/generate/' + team: (302, b''),
                 '/admin/tools/team-cards/download/' + team: (200, b'\x89PNG\r\n\x1a\n' + b'x' * 200)}
        probe.curl = Mock(side_effect=lambda path, *_, **__: pages.get(path, (200, b'<p>The active season has no teams</p>')))

        # when
        kind = probe.verify_graphic({})

        # then
        self.assertEqual('restored-season-team-card', kind, 'an active season without teams must not fail the proof')


class ProbeCredentialProofTest(unittest.TestCase):
    def setUp(self):
        from types import SimpleNamespace
        from unittest.mock import Mock
        fixture = RecoveryUnitTest()
        fixture.setUp()
        self.addCleanup(fixture.temp.cleanup)
        self.failure = None
        runtime = SimpleNamespace(root=fixture.unit.parent)
        self.probe = recovery.Probe(runtime, fixture.unit, fixture.manifest, 'sha256:' + 'a' * 64, 'sha256:' + 'b' * 64)
        def docker(arguments, **kwargs):
            if arguments[0] == 'inspect':
                return b'[{"State":{"Running":true}}]'
            if arguments[:3] == ['exec', self.probe.prefix + '-app', 'sha256sum']:
                if self.failure == 'google-unreadable':
                    raise ValueError('private Docker diagnostic')
                checksum = '0' * 64 if self.failure == 'google-mismatch' else recovery.sha256(fixture.unit / 'google.json')
                return (checksum + '  /run/ctc/google-credentials.json\n').encode()
            if arguments[:2] == ['exec', self.probe.prefix + '-db']:
                if self.failure == 'root-socket-bypass':
                    if '--protocol=TCP' in arguments[-1]:
                        raise ValueError('private Docker diagnostic')
                    return b'1\n'
                if self.failure == 'root-login':
                    raise ValueError('private Docker diagnostic')
                return b'0\n' if self.failure == 'root-result' else b'1\n'
            raise AssertionError(arguments)
        runtime.docker = Mock(side_effect=docker)
        def curl(path, environment, authenticated=True, data=None):
            if path == '/actuator/info':
                return 200, b'{"ctcRecovery":{"version":1,"outboundEnabled":false}}'
            if path == '/admin/teams' and not authenticated:
                return 401, b''
            return 200, b''
        self.probe.curl = curl

    def test_healthy_authenticated_app_still_requires_restored_credentials(self):
        for failure in ['google-unreadable', 'google-mismatch', 'root-login', 'root-result', 'root-socket-bypass']:
            self.failure = failure
            with self.subTest(failure=failure), self.assertRaisesRegex(ValueError, 'credential'):
                self.probe.verify_application({})

    def test_exact_google_bytes_and_database_root_login_complete_application_proof(self):
        self.probe.verify_application({})
        calls = [call.args[0] for call in self.probe.runtime.docker.call_args_list]
        self.assertIn(['exec', self.probe.prefix + '-app', 'sha256sum', '/run/ctc/google-credentials.json'], calls)
        self.assertTrue(any(call[:2] == ['exec', self.probe.prefix + '-db'] for call in calls))
