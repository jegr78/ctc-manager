import json
import importlib.util
from unittest.mock import patch
import os
from pathlib import Path
import subprocess
import socket
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
LAUNCHER = ROOT / 'deploy/ctc-manager'
DIGEST = 'sha256:' + 'a' * 64


class RecipeTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name).resolve()
        self.install = self.base / 'instance'
        self.install.mkdir(mode=0o700)
        (self.install / 'config').mkdir(mode=0o700)
        (self.install / 'secrets').mkdir(mode=0o700)
        self.runtime = self.base / 'runtime'
        self.runtime.mkdir(mode=0o700)
        self.socket_path = self.runtime / 'docker.sock'
        self.socket = socket.socket(socket.AF_UNIX)
        self.socket.bind(str(self.socket_path))
        self.socket_path.chmod(0o600)
        self.addCleanup(self.socket.close)
        self.config = {
            'format': 1, 'project': 'ctc-manager',
            'dockerHost': 'unix://' + str(self.socket_path),
            'appImage': 'ghcr.io/jegr78/ctc-manager@' + DIGEST,
            'databaseImage': 'mariadb@' + DIGEST,
            'appEnvFile': str(self.install / 'secrets/app.env'),
            'databasePasswordFile': str(self.install / 'secrets/db-password'),
            'databaseRootPasswordFile': str(self.install / 'secrets/db-root-password'),
            'googleCredentialsFile': str(self.install / 'secrets/google.json'),
        }
        for name, content in [('app.env', 'SPRING_SECURITY_USER_NAME=owner\nSPRING_SECURITY_USER_PASSWORD=private-fixture\nDATABASE_USERNAME=ctc\nDATABASE_PASSWORD=private-fixture\n'), ('db-password', 'private-fixture'), ('db-root-password', 'private-root'), ('google.json', '{}')]:
            target = self.install / 'secrets' / name
            target.write_text(content)
            target.chmod(0o600)
        self.bin = self.base / 'bin'
        self.bin.mkdir()
        self.calls = self.base / 'calls'
        docker = self.bin / 'docker'
        docker.write_text('''#!/usr/bin/env python3
import json, os, sys
if os.environ.get('EXPECTED_CWD') and os.getcwd() != os.environ['EXPECTED_CWD']:
 sys.exit('inaccessible inherited working directory')
with open(os.environ['CALLS'], 'a') as f: f.write(json.dumps(sys.argv[1:])+'\\n')
if 'compose' in sys.argv:
 with open(os.environ['CALLS']+'.env', 'w') as f: json.dump({k:v for k,v in os.environ.items() if k.startswith('CTC_')}, f)
if 'info' in sys.argv:
 print(json.dumps({'SecurityOptions': ['name='+os.environ.get('DAEMON','rootless')], 'MemoryLimit': os.environ.get('MEMORY','true') == 'true'}))
elif 'ps' in sys.argv: print('[]')
''')
        docker.chmod(0o700)
        python = self.bin / 'python3'
        python.write_text('#!' + sys.executable + '\n' + """
import os, sys
if len(sys.argv) > 2 and sys.argv[1] == '-c' and 's.bind' in sys.argv[2]:
    import socket
    from unittest.mock import patch
    failure = OSError('fixture port occupied') if os.environ.get('CTC_FIXTURE_PORT_OCCUPIED') == '1' else None
    with patch.object(socket.socket, 'bind', side_effect=failure) as bind:
        try:
            exec(sys.argv[2])
        finally:
            bind.assert_called_once_with(('127.0.0.1', 9092))
else:
    os.execv(""" + repr(sys.executable) + """, [""" + repr(sys.executable) + """] + sys.argv[1:])
""")
        python.chmod(0o700)
        self.env = {**os.environ, 'PATH': str(self.bin) + os.pathsep + os.environ['PATH'], 'CALLS': str(self.calls), 'XDG_RUNTIME_DIR': str(self.runtime), 'CTC_FIXTURE_PORT_OCCUPIED': '0'}
        self.write_config()

    def write_config(self):
        path = self.install / 'config/installation.json'
        path.write_text(json.dumps(self.config))
        path.chmod(0o600)

    def run_cli(self, command='doctor'):
        return subprocess.run(['bash', str(LAUNCHER), '--directory', str(self.install)] + ([command] if isinstance(command, str) else command), env=self.env, capture_output=True, text=True)

    def wrap_python(self, rule):
        wrapper = self.bin / 'python3'
        wrapper.write_text('#!' + sys.executable + '\nimport json,os,sys\n' + rule +
                           'os.execv(' + repr(sys.executable) + ', [' + repr(sys.executable) + '] + sys.argv[1:])\n')
        wrapper.chmod(0o700)

    def test_removed_operations_are_rejected(self):
        for operation in ['update-check', 'update', 'restore-check', 'backup-check', 'prune']:
            with self.subTest(operation=operation):
                result = self.run_cli([operation, '--release', '1.24.0'])
                self.assertNotEqual(0, result.returncode)
                self.assertIn('unknown operation', result.stderr)
                self.assertFalse(self.calls.exists())

    def test_mutations_keep_no_journal(self):
        result = self.run_cli('up')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse((self.install / 'state/operation.json').exists(), 'the launcher keeps no operation journal')

    def test_deploy_runs_rollout_while_holding_the_lock(self):
        record = self.base / 'rollout.json'
        self.wrap_python('if sys.argv[1].endswith("/lib/rollout.py"):\n'
                         ' json.dump({"argv": sys.argv[2:], "lock": os.path.isdir(sys.argv[3] + "/.ctc-manager.lock")}, open(' + repr(str(record)) + ', "w"))\n'
                         ' sys.exit(0)\n')
        result = self.run_cli(['deploy', '1.60.0', '--allow-database-upgrade'])
        self.assertEqual(0, result.returncode, result.stderr)
        seen = json.loads(record.read_text())
        self.assertTrue(seen['lock'], 'rollout must run under the installation lock')
        self.assertEqual(['deploy', '1.60.0', '--allow-database-upgrade'], seen['argv'][-3:])
        self.assertFalse((self.install / '.ctc-manager.lock').exists())

    def test_backup_pin_runs_maintenance_under_the_lock(self):
        record = self.base / 'pin.json'
        self.wrap_python('if sys.argv[1].endswith("/lib/maintenance.py"):\n'
                         ' json.dump({"argv": sys.argv[2:], "lock": os.path.isdir(sys.argv[3] + "/.ctc-manager.lock")}, open(' + repr(str(record)) + ', "w"))\n'
                         ' sys.exit(0)\n')
        result = self.run_cli(['backup-pin', 'recovery-before-import'])
        self.assertEqual(0, result.returncode, result.stderr)
        seen = json.loads(record.read_text())
        self.assertTrue(seen['lock'], 'a pin must not race a prune')
        self.assertEqual(['pin', 'recovery-before-import'], seen['argv'][-2:])
        for arguments in [['backup-pin'], ['backup-unpin', 'a', 'b'], ['backup-pins', 'extra']]:
            with self.subTest(arguments=arguments):
                self.assertNotEqual(0, self.run_cli(arguments).returncode)

    def test_maintenance_is_an_alias_of_backup(self):
        record = self.base / 'rollout.json'
        self.wrap_python('if sys.argv[1].endswith("/lib/rollout.py"):\n'
                         ' json.dump(sys.argv[2:], open(' + repr(str(record)) + ', "w"))\n'
                         ' sys.exit(0)\n')
        result = self.run_cli('maintenance')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual('backup', json.loads(record.read_text())[-1], 'installed units still call maintenance')

    def test_waiting_mutation_refuses_after_its_lock_budget(self):
        lock = self.install / '.ctc-manager.lock'
        lock.mkdir(mode=0o700)
        (lock / 'owner').write_text('existing-owner')
        self.env['CTC_LOCK_WAIT_SECONDS'] = '1'
        result = self.run_cli(['deploy', '1.60.0'])
        self.assertNotEqual(0, result.returncode)
        self.assertIn('lock', result.stderr)
        self.assertEqual('existing-owner', (lock / 'owner').read_text())

    def test_storage_generation_stays_the_volume_prefix(self):
        self.config.update(storageGeneration='recovery-20261101', outboundPaused=True)
        self.write_config()
        result = self.run_cli('up')
        self.assertEqual(0, result.returncode, result.stderr)
        actual = json.loads(Path(str(self.calls) + '.env').read_text())
        self.assertEqual('ctc-manager_recovery-20261101_database', actual.get('CTC_DATABASE_VOLUME'))
        self.assertEqual('ctc-manager_recovery-20261101_data', actual.get('CTC_DATA_VOLUME'))
        self.assertEqual('false', actual.get('CTC_OUTBOUND_ENABLED'))

    def test_invalid_storage_generation_refuses_before_docker(self):
        self.config['storageGeneration'] = '../courtside'
        self.write_config()
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('storageGeneration', result.stderr)
        self.assertFalse(self.calls.exists())

    def test_outbound_pause_requires_boolean(self):
        self.config['outboundPaused'] = 'false'
        self.write_config()
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('outboundPaused', result.stderr)
        self.assertFalse(self.calls.exists())

    def test_valid_rootless_configuration_reports_missing_backup_protection(self):
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('local-missing', result.stdout)
        self.assertIn('rootless', result.stdout)
        self.assertNotIn('private-fixture', result.stdout + result.stderr)

    def test_rootful_daemon_refuses_before_compose(self):
        self.env['DAEMON'] = 'seccomp'
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('rootless', result.stderr)
        self.assertNotIn('compose', self.calls.read_text())

    def test_missing_memory_enforcement_refuses(self):
        self.env['MEMORY'] = 'false'
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('memory', result.stderr)
        self.assertNotIn('compose', self.calls.read_text())

    def test_wrong_user_socket_refuses_before_docker(self):
        self.config['dockerHost'] = 'unix:///var/run/docker.sock'
        self.write_config()
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('socket', result.stderr)
        self.assertFalse(self.calls.exists())

    def test_unpinned_image_refuses(self):
        self.config['appImage'] = 'ctc-manager:latest'
        self.write_config()
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('digest', result.stderr)
        self.assertFalse(self.calls.exists())

    def test_missing_secret_refuses_without_printing_contents(self):
        Path(self.config['appEnvFile']).unlink()
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('appEnvFile', result.stderr)
        self.assertNotIn('private-fixture', result.stderr)

    def test_world_readable_secret_refuses(self):
        Path(self.config['appEnvFile']).chmod(0o644)
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('private', result.stderr)

    def test_secret_outside_installation_refuses(self):
        target = self.base / 'elsewhere'
        target.write_text('never print this')
        target.chmod(0o600)
        self.config['appEnvFile'] = str(target)
        self.write_config()
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('installation', result.stderr)

    def test_symlink_config_refuses(self):
        path = self.install / 'config/installation.json'
        other = self.install / 'other.json'
        path.rename(other)
        path.symlink_to(other)
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('symlink', result.stderr)

    def test_live_lock_refuses_mutation(self):
        lock = self.install / '.ctc-manager.lock'
        lock.mkdir(mode=0o700)
        (lock / 'owner').write_text(str(os.getpid()))
        self.env['CTC_SHORT_LOCK_WAIT_SECONDS'] = '1'
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('lock', result.stderr)
        self.assertNotIn('compose', self.calls.read_text() if self.calls.exists() else '')

    def test_short_operations_wait_for_a_briefly_held_lock(self):
        lock = self.install / '.ctc-manager.lock'
        lock.mkdir(mode=0o700)
        (lock / 'owner').write_text('phpmyadmin-start')
        release = subprocess.Popen(['sh', '-c', 'sleep 1; rm -rf "$0"', str(lock)])
        self.addCleanup(release.wait)
        self.env['CTC_SHORT_LOCK_WAIT_SECONDS'] = '10'
        result = self.run_cli('up')
        self.assertEqual(0, result.returncode, result.stderr)

    def test_stop_targets_only_ctc_app_and_releases_lock(self):
        result = self.run_cli('stop')
        self.assertEqual(0, result.returncode, result.stderr)
        calls = [json.loads(line) for line in self.calls.read_text().splitlines()]
        mutation = next(call for call in calls if 'compose' in call)
        self.assertEqual(['stop', 'app'], mutation[-2:])
        self.assertIn('ctc-manager', mutation)
        self.assertFalse((self.install / '.ctc-manager.lock').exists())

    def test_unknown_command_is_read_only(self):
        result = self.run_cli('prune-everything')
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(self.calls.exists())

    def test_occupied_port_refuses_before_start(self):
        self.env['CTC_FIXTURE_PORT_OCCUPIED'] = '1'
        result = self.run_cli('up')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('9092', result.stderr)
        calls = [json.loads(line) for line in self.calls.read_text().splitlines()]
        self.assertFalse(any('up' in call for call in calls))
        self.assertFalse((self.install / '.ctc-manager.lock').exists())

    def test_compose_has_private_binding_and_persistent_storage(self):
        environment = {**os.environ,
            'CTC_APP_IMAGE': self.config['appImage'], 'CTC_DATABASE_IMAGE': self.config['databaseImage'],
            'CTC_APP_ENV_FILE': self.config['appEnvFile'],
            'CTC_DB_PASSWORD_FILE': self.config['databasePasswordFile'],
            'CTC_DB_ROOT_PASSWORD_FILE': self.config['databaseRootPasswordFile'],
            'CTC_GOOGLE_FILE': self.config['googleCredentialsFile']}
        result = subprocess.run(['docker', 'compose', '--env-file', '/dev/null', '-f',
            str(ROOT / 'deploy/compose.yaml'), 'config', '--format', 'json'],
            env=environment, text=True, capture_output=True)
        self.assertEqual(0, result.returncode, result.stderr)
        services = json.loads(result.stdout)['services']
        self.assertNotIn('ports', services['db'])
        self.assertEqual('127.0.0.1', services['app']['ports'][0]['host_ip'])
        self.assertEqual('prod', services['app']['environment']['SPRING_PROFILES_ACTIVE'])
        self.assertEqual('framework', services['app']['environment']['SERVER_FORWARD_HEADERS_STRATEGY'])
        self.assertIn('-Duser.timezone=Europe/Berlin', services['app']['environment']['JAVA_TOOL_OPTIONS'])
        self.assertEqual(3221225472, int(services['app']['mem_limit']))
        self.assertIn('-XX:MaxRAMPercentage=33.0', services['app']['environment']['JAVA_TOOL_OPTIONS'])
        self.assertTrue(any(v['target'] == '/app/data' for v in services['app']['volumes']))
        self.assertEqual('unless-stopped', services['db']['restart'])
        self.assertEqual('1', services['db']['environment'].get('MARIADB_AUTO_UPGRADE'),
                         'a new MariaDB version must upgrade the system tables of the existing volume')
        self.assertEqual('2m0s', services['db'].get('stop_grace_period'),
                         'a rollback must not kill a running system-table upgrade after ten seconds')
        credentials = next(v for v in services['app']['volumes'] if v['target'] == '/run/ctc')
        self.assertTrue(credentials['read_only'])
        self.assertEqual('service_completed_successfully', services['app']['depends_on']['credentials-init']['condition'])
        self.assertEqual('none', services['credentials-init']['network_mode'])

    def test_every_compose_file_runs_the_app_below_an_init_process(self):
        for name in ['deploy/compose.yaml', 'docker-compose.yml', 'docker-compose.prod.yml', 'sim/compose.yaml']:
            with self.subTest(name):
                result = subprocess.run(['docker', 'compose', '--env-file', '/dev/null', '-f', str(ROOT / name),
                    'config', '--no-interpolate', '--no-path-resolution', '--format', 'json'], text=True, capture_output=True)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIs(True, json.loads(result.stdout)['services']['app'].get('init'),
                              'Java as PID 1 never reaps the browser processes that outlive their parent')

    def test_compose_metrics_and_exporter_stay_private_with_previous_release_environment(self):
        environment = {**os.environ,
            'CTC_APP_IMAGE': self.config['appImage'], 'CTC_DATABASE_IMAGE': self.config['databaseImage'],
            'CTC_APP_ENV_FILE': self.config['appEnvFile'],
            'CTC_DB_PASSWORD_FILE': self.config['databasePasswordFile'],
            'CTC_DB_ROOT_PASSWORD_FILE': self.config['databaseRootPasswordFile'],
            'CTC_GOOGLE_FILE': self.config['googleCredentialsFile']}
        result = subprocess.run(['docker', 'compose', '--env-file', '/dev/null', '--project-directory', str(self.install),
            '-f', str(ROOT / 'deploy/compose.yaml'), 'config', '--format', 'json'],
            env=environment, text=True, capture_output=True)
        self.assertEqual(0, result.returncode, 'compose must render with the previous release environment: ' + result.stderr)
        services = json.loads(result.stdout)['services']
        published = {}
        for name, service in services.items():
            for port in service.get('ports', []):
                self.assertEqual('127.0.0.1', port['host_ip'], name + ' publishes beyond loopback')
                published[int(port['published'])] = (name, port['target'])
        self.assertEqual({9092: ('app', 8080), 9190: ('app', 8081), 9191: ('db-exporter', 9104)}, published)
        app = services['app']['environment']
        self.assertEqual('8081', str(app['MANAGEMENT_SERVER_PORT']))
        self.assertEqual('health,prometheus', app['MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE'])
        self.assertIn('http://localhost:8081/actuator/health', services['app']['healthcheck']['test'])
        exporter, account = services['db-exporter'], services['db-exporter-account']
        self.assertNotIn('database', exporter.get('networks', {}), 'the database writer guard must not see the exporter')
        self.assertEqual('none', account['network_mode'])
        self.assertRegex(exporter['image'], r'^prom/mysqld-exporter:v\d+\.\d+\.\d+@sha256:[a-f0-9]{64}$')
        socket_volume = next(v for v in services['db']['volumes'] if v['target'] == '/run/mysqld')
        for service in [exporter, account]:
            mounts = {v['target']: v for v in service['volumes']}
            self.assertEqual(socket_volume['source'], mounts['/run/mysqld']['source'])
            self.assertTrue(service['read_only'])
            self.assertEqual(['ALL'], service['cap_drop'])
            self.assertNotIn('/var/lib/mysql', mounts)
        self.assertEqual('999:999', exporter['user'], 'unix_socket maps uid 999 to the mysql account')
        self.assertNotIn('password', json.dumps(exporter).lower(), 'the exporter needs no password')
        self.assertTrue(next(v for v in exporter['volumes'] if v['target'] == '/run/mysqld')['read_only'])
        self.assertEqual('service_healthy', account['depends_on']['db']['condition'])
        self.assertEqual('service_completed_successfully', exporter['depends_on']['db-exporter-account']['condition'])
        script = ' '.join(account['command'])
        for statement in ["CREATE USER IF NOT EXISTS 'mysql'@'localhost' IDENTIFIED VIA unix_socket", 'MAX_USER_CONNECTIONS 3',
                          "GRANT PROCESS, REPLICATION CLIENT ON *.* TO 'mysql'@'localhost'",
                          "GRANT SELECT ON performance_schema.* TO 'mysql'@'localhost'"]:
            self.assertIn(statement, script)
        grants = [line.strip() for line in script.splitlines() if line.strip().startswith('GRANT ')]
        self.assertEqual(2, len(grants), 'the exporter account gets exactly the two documented grants')
        self.assertLess(script.index("REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'mysql'@'localhost'"),
                        script.index(grants[0]), 'manual extra grants are removed before every grant')
        self.assertEqual('true', str(services['app']['environment']['MANAGEMENT_ENDPOINT_HEALTH_PROBES_ADD_ADDITIONAL_PATHS']))
        self.assertIn('--no-collect.slave_status', ' '.join(exporter['command']))

    def test_symlink_socket_refuses_before_docker(self):
        target = self.runtime / 'other.sock'
        self.socket_path.rename(target)
        self.socket_path.symlink_to(target)
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('socket', result.stderr)
        self.assertFalse(self.calls.exists())

    def test_regular_file_socket_refuses_before_docker(self):
        self.socket_path.unlink()
        self.socket_path.write_text('not a socket')
        result = self.run_cli()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('socket', result.stderr)
        self.assertFalse(self.calls.exists())

    def test_foreign_socket_owner_refuses(self):
        spec = importlib.util.spec_from_file_location('deployment_config', ROOT / 'deploy/lib/config.py')
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        original = Path.lstat
        def foreign(path, *args, **kwargs):
            metadata = original(path, *args, **kwargs)
            if path == self.socket_path:
                values = list(metadata)
                values[4] = os.getuid() + 1
                return os.stat_result(values)
            return metadata
        with patch.dict(os.environ, {'XDG_RUNTIME_DIR': str(self.runtime)}), patch.object(Path, 'lstat', foreign):
            with self.assertRaisesRegex(ValueError, 'socket.*owned'):
                module.load(self.install)

    def test_launcher_does_not_inherit_operator_working_directory(self):
        self.env['EXPECTED_CWD'] = str(self.install)
        result = self.run_cli('stop')
        self.assertEqual(0,result.returncode,result.stderr)
