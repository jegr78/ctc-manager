import os
import pathlib
import stat
import subprocess
import tempfile
import unittest
import zipfile

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "ctc-sim.sh"


class CtcSimScriptTest(unittest.TestCase):

    def setUp(self):
        self.work = pathlib.Path(tempfile.mkdtemp())
        self.bin = self.work / "bin"
        self.bin.mkdir()
        self.calls = self.work / "calls.log"
        self.fake("docker", """
            echo "docker $* password=${CTC_SIM_ADMIN_PASSWORD:+set} profiles=${CTC_SIM_PROFILES:-}" >> "$CALLS"
            if [ "$1" = "context" ]; then
              cat "$FAKE/docker-host" 2>/dev/null || echo "unix:///var/run/docker.sock"
            fi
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

    def test_given_a_remote_docker_host_when_running_any_command_then_refuse_before_compose(self):
        for command in ("up", "down", "reset", "status", "seed-catalog"):
            # when
            result = self.run_script(command, DOCKER_HOST="tcp://10.0.0.5:2376")

            # then
            self.assertNotEqual(0, result.returncode, command)
            self.assertIn("tcp://10.0.0.5:2376", result.stderr, command)
        self.assertFalse([call for call in self.logged() if not call.startswith("docker context")],
                         "no Docker or HTTP call reaches another machine")

    def test_given_a_remote_docker_context_when_starting_then_refuse_before_compose(self):
        # given
        (self.work / "docker-host").write_text("ssh://box\n")

        # when
        result = self.run_script("up")

        # then
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ssh://box", result.stderr)
        self.assertFalse([call for call in self.logged() if " compose " in call])

    def test_given_a_local_docker_socket_in_docker_host_when_starting_then_run(self):
        # when
        result = self.run_script("up", DOCKER_HOST="unix:///run/user/501/docker.sock")

        # then
        self.assertEqual(0, result.returncode, result.stderr)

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
        result = self.run_script("up", COMPOSE_PROJECT_NAME="ctc-manager", CTC_SIM_PROFILES="prod")
        self.run_script("status")
        self.run_script("reset")

        # then
        self.assertEqual(0, result.returncode, result.stderr)
        compose = [call for call in self.logged() if call.startswith("docker compose")]
        self.assertTrue(compose)
        for call in compose:
            self.assertIn("-p ctc-sim", call)
            self.assertIn("password=set", call, "Compose needs the admin password to read the file")
            self.assertTrue(call.endswith("profiles=docker,sim"), "a plain instance runs without demo data: " + call)
            self.assertNotIn("ctc-manager", call.replace(str(SCRIPT.parent / "compose.yaml"), "compose.yaml"))
        self.assertTrue(any(" up -d --build" in call for call in compose))
        self.assertTrue(any(" down -v" in call for call in compose), "reset drops the volumes of ctc-sim only")
        password = self.work / "home" / "secrets" / "admin-password"
        self.assertEqual("700", oct((self.work / "home" / "secrets").stat().st_mode)[-3:])
        self.assertGreaterEqual(len(password.read_text().strip()), 24)

    def export_fake(self):
        self.fake("curl", """
            echo "curl $*" >> "$CALLS"
            case " $* " in *" -K - "*|*" --config - "*) cat >> "$FAKE/curl-config" ;; esac
            case "$*" in *"/admin/backup "*|*"/admin/backup") echo '<input type="hidden" name="_csrf" value="tok"/>' ;; esac
            case "$*" in *"/admin/backup/export"*)
              out=""; prev=""; for a in "$@"; do [ "$prev" = "-o" ] && out="$a"; prev="$a"; done
              cp "$FAKE/export.zip" "$out" ;;
            esac
            exit 0""")
        (self.work / "home" / "secrets").mkdir(parents=True)
        (self.work / "home" / "secrets" / "admin-password").write_text("s3cret-value\n")

    def archive(self, cars, tracks, files):
        with zipfile.ZipFile(self.work / "export.zip", "w") as archive:
            archive.writestr("manifest.json", '{"table_counts": {"cars": %d, "tracks": %d}}' % (cars, tracks))
            for name in files:
                archive.writestr(name, b"png")

    def seed(self):
        return subprocess.run(["bash", str(SCRIPT), "seed-catalog"], stdin=subprocess.DEVNULL, capture_output=True,
                              text=True, timeout=30,
                              env=dict(os.environ, PATH="%s:%s" % (self.bin, os.environ["PATH"]), CALLS=str(self.calls),
                                       FAKE=str(self.work), CTC_SIM_HOME=str(self.work / "home")))

    def test_given_seed_catalog_when_run_without_input_then_an_empty_demo_instance_is_exported(self):
        # given
        self.export_fake()
        self.archive(580, 122, ["uploads/cars/a/car1.png", "uploads/tracks/b/t1.png"])

        # when
        result = self.seed()

        # then
        self.assertEqual(0, result.returncode, result.stderr)
        compose = [call for call in self.logged() if call.startswith("docker compose")]
        up = [i for i, call in enumerate(compose) if " up -d --build" in call]
        self.assertEqual(1, len(up), compose)
        self.assertIn(" down -v", compose[up[0] - 1], "the import needs an instance without cars and tracks")
        self.assertTrue(compose[up[0]].endswith("profiles=docker,sim,demo"), "CTC imports the GT7 catalog itself")
        self.assertIn(" down -v", compose[-1], "no demo instance stays behind")
        self.assertTrue((self.work / "home" / "catalog-seed.zip").is_file())

    def test_given_export_without_cars_when_seeding_then_it_fails_and_writes_no_seed(self):
        # given
        self.export_fake()
        self.archive(0, 122, ["uploads/tracks/b/t1.png"])

        # when
        result = self.seed()

        # then
        self.assertNotEqual(0, result.returncode)
        self.assertIn("cars", result.stderr)
        self.assertFalse((self.work / "home" / "catalog-seed.zip").exists())

    def test_given_export_without_images_when_seeding_then_it_fails(self):
        # given
        self.export_fake()
        self.archive(580, 122, [])

        # when
        result = self.seed()

        # then
        self.assertNotEqual(0, result.returncode)
        self.assertIn("image", result.stderr)

    def test_given_seed_catalog_when_exporting_then_the_password_never_appears_on_a_command_line(self):
        # given
        self.export_fake()
        self.archive(580, 122, ["uploads/cars/a/car1.png", "uploads/tracks/b/t1.png"])

        # when
        result = self.seed()

        # then
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertFalse([call for call in self.logged() if "s3cret-value" in call],
                         "other local users can read process arguments")
        self.assertIn("s3cret-value", (self.work / "curl-config").read_text(), "the credentials reach curl on stdin")


if __name__ == "__main__":
    unittest.main()
