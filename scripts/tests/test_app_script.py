import os
from pathlib import Path
import shutil
import signal
import subprocess
import tempfile
import time
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / 'app.sh'
TOOLS = ['bash', 'basename', 'cat', 'dirname', 'rm', 'seq', 'sleep']
REFUSE_KILL = 'kill() { [ "$1" = -0 ]; }\n'


class StopTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.script = self.root / 'scripts/app.sh'
        self.script.parent.mkdir()
        shutil.copy(SCRIPT, self.script)
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        for tool in TOOLS:
            (self.bin / tool).symlink_to(shutil.which(tool))
        if shutil.which('ps'):
            (self.bin / 'ps').symlink_to(shutil.which('ps'))
        else:
            self.tool('ps', '[ -e "/proc/$2" ]')
        self.listeners = self.root / 'listeners'
        self.clients = self.root / 'clients'

    def tool(self, name, body):
        path = self.bin / name
        path.write_text('#!/usr/bin/env bash\n' + body + '\n')
        path.chmod(0o755)

    def lsof(self, listeners=(), clients=()):
        self.listeners.write_text(''.join(f'{pid}\n' for pid in listeners))
        self.clients.write_text(''.join(f'{pid}\n' for pid in clients))
        self.tool('lsof', f'cat "{self.listeners}"\n'
                          f'case "$*" in *-sTCP:LISTEN*) ;; *) cat "{self.clients}" ;; esac')

    def process(self):
        """A process outside this test's children, so its end leaves no zombie."""
        started = subprocess.run(['bash', '-c', 'sleep 120 >/dev/null 2>&1 & echo $!'], capture_output=True, text=True, check=True)
        pid = int(started.stdout)
        self.addCleanup(lambda: self.running(pid) and os.kill(pid, signal.SIGKILL))
        return pid

    @staticmethod
    def running(pid):
        try:
            os.kill(pid, 0)
            return True
        except ProcessLookupError:
            return False

    def family(self):
        """A process that takes its child down with it, both outside this test's children."""
        script = self.root / 'parent.sh'
        script.write_text('sleep 120 &\nchild=$!\ntrap "kill $child; exit" TERM\necho $child > "$1"\nwait\n')
        child = self.root / 'child'
        started = subprocess.run(['bash', '-c', f'bash "{script}" "{child}" >/dev/null 2>&1 & echo $!'],
                                 capture_output=True, text=True, check=True)
        for _ in range(100):
            if child.exists() and child.read_text().strip():
                break
            time.sleep(0.05)
        pids = [int(started.stdout), int(child.read_text())]
        for pid in pids:
            self.addCleanup(lambda pid=pid: self.running(pid) and os.kill(pid, signal.SIGKILL))
        return pids

    def stop(self, **environment):
        return subprocess.run([str(self.bin / 'bash'), str(self.script), 'stop', 'dev'], capture_output=True, text=True,
                              env={'PATH': str(self.bin), **environment}, timeout=30)

    def test_stop_ends_the_listener_and_spares_a_connected_browser(self):
        app, browser = self.process(), self.process()
        self.lsof(listeners=[app], clients=[browser])
        result = self.stop()
        self.assertFalse(self.running(app), 'the app listening on the port ends')
        self.assertTrue(self.running(browser), 'a client of the port keeps running')
        self.assertIn('Stopped (profile dev).', result.stdout)

    def test_stop_without_a_listener_touches_no_client(self):
        browser = self.process()
        self.lsof(clients=[browser])
        result = self.stop()
        self.assertTrue(self.running(browser), 'a client of the port keeps running')
        self.assertIn("No running app found for profile 'dev'.", result.stdout)

    def test_stop_ends_every_listener(self):
        listeners = [self.process(), self.process()]
        for finder in ['lsof', 'fuser']:
            with self.subTest(finder=finder):
                self.lsof(listeners=listeners)
                if finder == 'fuser':
                    (self.bin / 'lsof').unlink()
                    listeners = [self.process(), self.process()]
                    self.tool('fuser', f'printf " %s" {listeners[0]} {listeners[1]}')
                result = self.stop()
                self.assertEqual([self.running(pid) for pid in listeners], [False, False])
                self.assertIn('Stopped (profile dev).', result.stdout)

    def test_stop_counts_a_child_that_ended_with_its_parent(self):
        parent, child = self.family()
        self.lsof(listeners=[parent, child])
        result = self.stop()
        self.assertEqual([self.running(parent), self.running(child)], [False, False])
        self.assertIn('Stopped (profile dev).', result.stdout)
        self.assertEqual((result.returncode, result.stderr), (0, ''))

    def test_stop_reports_a_process_it_could_not_end(self):
        refusing = self.root / 'refusing.sh'
        refusing.write_text(REFUSE_KILL)
        app = self.process()
        self.lsof(listeners=[app])
        result = self.stop(BASH_ENV=str(refusing))
        self.assertTrue(self.running(app))
        self.assertNotIn('Stopped', result.stdout)
        self.assertIn('Could not stop PID', result.stderr)
        self.assertNotEqual(result.returncode, 0)


if __name__ == '__main__':
    unittest.main()
