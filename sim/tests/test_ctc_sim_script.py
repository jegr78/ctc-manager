import os
import pathlib
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "ctc-sim.sh"


class CtcSimScriptTest(unittest.TestCase):

    def setUp(self):
        self.work = pathlib.Path(tempfile.mkdtemp())
        self.bin = self.work / "bin"
        self.bin.mkdir()
        self.calls = self.work / "calls.log"
        self.fake("docker", """
            echo "docker $* password=${CTC_SIM_ADMIN_PASSWORD:+set}" >> "$CALLS"
            if [ "$1" = "ps" ]; then
              case "$*" in *"publish=9096"*) cat "$FAKE/owner-9096" 2>/dev/null ;; *"publish=8790"*) cat "$FAKE/owner-8790" 2>/dev/null ;; esac
            fi
            exit 0""")
        self.fake("lsof", """
            case "$*" in *":9096"*) [ -f "$FAKE/listen-9096" ] ;; *":8790"*) [ -f "$FAKE/listen-8790" ] ;; *) exit 1 ;; esac""")
        self.fake("curl", 'echo "curl $*" >> "$CALLS"; exit 0')

    def fake(self, name, body):
        path = self.bin / name
        path.write_text("#!/usr/bin/env bash\n" + "\n".join(line.strip() for line in body.splitlines()) + "\n")
        path.chmod(path.stat().st_mode | stat.S_IEXEC)

    def run_script(self, *arguments, **environment):
        env = dict(os.environ, PATH="%s:%s" % (self.bin, os.environ["PATH"]), CALLS=str(self.calls),
                   FAKE=str(self.work), CTC_SIM_HOME=str(self.work / "home"), CTC_SIM_READY_TIMEOUT="2")
        env.update(environment)
        return subprocess.run(["bash", str(SCRIPT), *arguments], env=env, capture_output=True, text=True, timeout=30)

    def logged(self):
        return self.calls.read_text().splitlines() if self.calls.exists() else []

    def test_given_port_published_by_another_project_when_starting_then_refuse(self):
        # given
        (self.work / "owner-9096").write_text("ctc-manager-test\n")

        # when
        result = self.run_script("up")

        # then
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ctc-manager-test", result.stderr)
        self.assertFalse([call for call in self.logged() if " compose " in call], "nothing starts next to another project")

    def test_given_port_held_by_a_plain_process_when_starting_then_refuse(self):
        # given
        (self.work / "listen-8790").write_text("")

        # when
        result = self.run_script("up")

        # then
        self.assertNotEqual(0, result.returncode)
        self.assertIn("8790", result.stderr)
        self.assertFalse([call for call in self.logged() if " compose " in call])

    def test_given_free_ports_when_starting_then_only_the_ctc_sim_project_is_used(self):
        # when
        result = self.run_script("up", COMPOSE_PROJECT_NAME="ctc-manager")
        self.run_script("status")
        self.run_script("reset")

        # then
        self.assertEqual(0, result.returncode, result.stderr)
        compose = [call for call in self.logged() if call.startswith("docker compose")]
        self.assertTrue(compose)
        for call in compose:
            self.assertIn("-p ctc-sim", call)
            self.assertTrue(call.endswith("password=set"), "Compose needs the admin password to read the file: " + call)
            self.assertNotIn("ctc-manager", call.replace(str(SCRIPT.parent / "compose.yaml"), "compose.yaml"))
        self.assertTrue(any(" up -d --build" in call for call in compose))
        self.assertTrue(any(" down -v" in call for call in compose), "reset drops the volumes of ctc-sim only")
        password = self.work / "home" / "secrets" / "admin-password"
        self.assertEqual("700", oct((self.work / "home" / "secrets").stat().st_mode)[-3:])
        self.assertGreaterEqual(len(password.read_text().strip()), 24)


    def test_given_seed_catalog_when_exporting_then_the_password_never_appears_on_a_command_line(self):
        # given
        self.fake("curl", """
            echo "curl $*" >> "$CALLS"
            case " $* " in *" -K - "*|*" --config - "*) cat >> "$FAKE/curl-config" ;; esac
            case "$*" in *"/admin/backup "*|*"/admin/backup") echo '<input type="hidden" name="_csrf" value="tok"/>' ;; esac
            exit 0""")
        (self.work / "home" / "secrets").mkdir(parents=True)
        (self.work / "home" / "secrets" / "admin-password").write_text("s3cret-value\n")

        # when
        result = subprocess.run(["bash", str(SCRIPT), "seed-catalog"], input="\n", capture_output=True, text=True,
                                timeout=30, env=dict(os.environ, PATH="%s:%s" % (self.bin, os.environ["PATH"]),
                                                     CALLS=str(self.calls), FAKE=str(self.work),
                                                     CTC_SIM_HOME=str(self.work / "home")))

        # then
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse([call for call in self.logged() if "s3cret-value" in call],
                         "other local users can read process arguments")
        self.assertIn("s3cret-value", (self.work / "curl-config").read_text(), "the credentials reach curl on stdin")

if __name__ == "__main__":
    unittest.main()
