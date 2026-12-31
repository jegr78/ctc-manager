import os
import pathlib
import re
import stat
import subprocess
import sys
import tempfile
import unittest

SIM = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SIM))

from guides import script, timeline, youtube  # noqa: E402
from guides.command import GUIDES  # noqa: E402

HANDLERS = SIM.parent / "src/main/java/org/ctc/discord"


def steps(guide):
    return [step for chapter in guide.chapters for step in chapter.steps]


class GuideScriptsTest(unittest.TestCase):

    def test_given_the_guides_when_reading_captions_then_they_are_short_and_plain(self):
        for guide in GUIDES.values():
            texts = [text for step in steps(guide) for text in (step.caption, step.after) if text] + list(guide.facts) + list(guide.closing)
            for text in texts:
                with self.subTest(guide=guide.name, text=text):
                    self.assertLessEqual(len(text.split()), 20)
                    self.assertNotRegex(text, r"[–—]| - ")

    def test_given_the_guides_when_naming_channels_then_they_use_the_names_the_league_uses(self):
        for guide in GUIDES.values():
            texts = [text for step in steps(guide) for text in (step.caption, step.after) if text] + list(guide.closing)
            texts += [timeline.QUESTIONS, youtube.description(guide, "0:00 Start\n", None)]
            for text in texts:
                rest = re.sub("Private Team Channel|Match Day Channel", "", text)
                with self.subTest(guide=guide.name, text=text):
                    self.assertNotRegex(rest, "(?i)channel")

    def test_given_the_guides_when_reading_buttons_then_the_bot_has_them(self):
        source = "\n".join(path.read_text() for path in HANDLERS.rglob("*.java"))
        for guide in GUIDES.values():
            for step in steps(guide):
                if isinstance(step, (script.Click, script.Choose, script.Fill)):
                    label = getattr(step, "label", None) or getattr(step, "menu", None) or getattr(step, "field", None)
                    with self.subTest(guide=guide.name, label=label):
                        composed = re.fullmatch(r"(Choose |Search |Open )(track|car|category or One-Make|race values|race strategy|mandatory tyres|time)( catalog| form)?", label)
                        found = composed and all('"%s"' % part in source for part in composed.groups() if part)
                        if re.fullmatch(r"Send \d+ changes", label):
                            found = '"Send " + counted(planned.size(), "change")' in source
                        self.assertTrue(found or '"%s"' % label in source, label)

    def test_given_an_action_that_reaches_the_bot_when_reading_then_an_answer_is_expected(self):
        for guide in GUIDES.values():
            for step in steps(guide):
                if isinstance(step, (script.Click, script.Choose, script.Submit, script.Command)):
                    with self.subTest(guide=guide.name, step=step):
                        self.assertIsNotNone(step.expect)

    def test_given_the_guides_when_writing_the_youtube_texts_then_they_fit_and_name_everything(self):
        for guide in GUIDES.values():
            with self.subTest(guide=guide.name):
                title = youtube.title(guide)
                text = youtube.description(guide, "0:00 Start\n", "Song - Band")
                self.assertLessEqual(len(title), 70, "longer titles are cut in lists")
                self.assertIn("/" + guide.name, title)
                self.assertLess(len(text), 5000)
                self.assertNotRegex(title + text, "[<>]", "YouTube refuses angle brackets")
                for part in (*guide.facts, *guide.closing, "0:00 Start", "Music: Song - Band", "https://tinyurl.com/communityteamcup", "invented"):
                    self.assertIn(part, text)
                self.assertNotIn("Music:", youtube.description(guide, "0:00 Start\n", None))
                self.assertIn(guide.cover, [step.after for step in steps(guide)])

    def test_given_a_step_of_management_when_showing_its_result_then_an_answer_is_expected(self):
        for guide in GUIDES.values():
            for before, step in zip(steps(guide), steps(guide)[1:]):
                if isinstance(before, script.Offstage) and isinstance(step, script.Show):
                    with self.subTest(guide=guide.name):
                        self.assertIsNotNone(step.expect)

    def test_given_any_single_guide_when_reading_then_it_prepares_its_own_start(self):
        for guide in GUIDES.values():
            self.assertTrue(callable(guide.prepare), guide.name)


class GuideCommandTest(unittest.TestCase):

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.work = pathlib.Path(folder.name)
        (self.work / "bin").mkdir()
        (self.work / "home/guides/venv/bin").mkdir(parents=True)
        self.calls = self.work / "calls.log"
        self.calls.touch()
        self.fake(self.work / "bin/docker", 'if [ "$1" = ps ]; then cat "$FAKES/running" 2>/dev/null; fi; exit 0')
        self.fake(self.work / "bin/ffmpeg", "exit 0")
        self.fake(self.work / "ctc-sim.sh", 'echo "sim $* guild=${CTC_SIM_GUILD:-}" >> "$FAKES/calls.log"')
        self.fake(self.work / "home/guides/venv/bin/python", 'echo "python $*" >> "$FAKES/calls.log"; exit "${PLAY:-0}"')
        (self.work / "home/catalog-seed.zip").touch()
        (self.work / "home/guides/real-names.txt").touch()

    @staticmethod
    def fake(path, body):
        path.write_text("#!/usr/bin/env bash\n%s\n" % body)
        path.chmod(path.stat().st_mode | stat.S_IEXEC)

    def run_guide(self, *arguments, **environment):
        env = dict(os.environ, PATH="%s:%s" % (self.work / "bin", os.environ["PATH"]), FAKES=str(self.work), CTC_SIM_HOME=str(self.work / "home"),
                   CTC_SIM_SCRIPT=str(self.work / "ctc-sim.sh"), **environment)
        result = subprocess.run([str(SIM / "guides/guide.sh"), *arguments], env=env, capture_output=True, text=True)
        return result, self.calls.read_text().splitlines()

    def test_given_a_free_machine_when_recording_then_a_fresh_simulation_is_used_and_removed(self):
        result, calls = self.run_guide("record", "lineup")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["sim reset guild=guild-guides.json", "sim up guild=guild-guides.json", "python -B -m guides.command record lineup",
                          "sim reset guild=guild-guides.json", "python -B -m guides.command render lineup"], calls)

    def test_given_a_failed_recording_when_it_ends_then_the_simulation_is_stopped_and_the_failure_kept(self):
        result, calls = self.run_guide("record", "lineup", PLAY="3")
        self.assertEqual(3, result.returncode)
        self.assertEqual("sim reset guild=guild-guides.json", calls[-1])

    def test_given_a_running_simulation_when_recording_then_it_is_left_alone(self):
        (self.work / "running").write_text("abc\n")
        result, calls = self.run_guide("record", "lineup")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("already running", result.stderr)
        self.assertEqual([], calls)

    def test_given_no_list_of_real_names_when_recording_then_nothing_is_started_or_deleted(self):
        (self.work / "home/guides/real-names.txt").unlink()
        result, calls = self.run_guide("record", "lineup")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("real-names.txt", result.stderr)
        self.assertEqual([], calls)

    def test_given_only_rendering_when_running_then_no_simulation_starts(self):
        _, calls = self.run_guide("render", "lineup")
        self.assertEqual(["python -B -m guides.command render lineup"], calls)

    def test_given_an_unknown_guide_when_running_then_the_usage_is_shown(self):
        result, calls = self.run_guide("record", "nothing")
        self.assertEqual(2, result.returncode)
        self.assertEqual([], calls)


if __name__ == "__main__":
    unittest.main()
