import json
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from guides.recorder import StepFailed, record, refreshed  # noqa: E402
from guides.script import (Chapter, Choose, Click, Command, Fill, Guide, Offstage, Say, SetTime, Show, Submit)  # noqa: E402


class FakeStage:
    """Answers every action with the next text of `answers`, or leaves the picture as it is."""

    def __init__(self, *answers):
        self.answers, self.shown, self.calls, self.open_dialog = list(answers), "start", [], False
        self.missing = []

    def act(self, *call):
        self.calls.append(call)
        if self.answers:
            self.shown = self.answers.pop(0)

    def show(self, who, channel):
        self.calls.append(("show", who, channel))

    def box(self, who, kind, name):
        return {"x": 100, "y": 200, "width": 40, "height": 20}

    def area(self, who):
        return {"x": 0, "y": 0, "width": 1280, "height": 620}

    def focus(self, who):
        return {"x": 0, "y": 0, "width": 640, "height": 310}

    def click(self, who, kind, name):
        self.act("click", kind, name)

    def type(self, who, field, text):
        self.calls.append(("type", field, text))

    def enter(self, who):
        self.act("enter")

    def say(self, who, channel, text):
        self.act("say", text)

    def text(self, who):
        return self.shown

    def wait(self, who, expect, before):
        return expect is None or expect in self.shown and self.shown != before

    def missing_pictures(self, who):
        return self.missing

    def dialog_open(self):
        return self.open_dialog

    def set_time(self, instant):
        self.calls.append(("time", instant))

    def shot(self, who, path):
        path.write_bytes(b"png")


class GuideRecorderTest(unittest.TestCase):

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.out = pathlib.Path(folder.name) / "lineup"

    def play(self, stage, *steps):
        guide = Guide("lineup", "Title", ("Fact",), (Chapter("One", steps),), None, ("Bye",), "About", "Do it", "Done")
        return json.loads((record(guide, stage, self.out, "admin") / "take.json").read_text())

    def test_given_each_kind_of_step_when_recording_then_every_visible_change_gives_one_shot(self):
        take = self.play(FakeStage(), Show("A", "team"), Command("A", "team", "/lineup"), Click("A", "Enter"), Say("A", "team", "Hi"),
                         Offstage(lambda admin: self.assertEqual("admin", admin)), SetTime("2027-03-18T19:00:00Z"))
        self.assertEqual(["show", "show", "type", "enter", "click", "say"], [shot["kind"] for shot in take["shots"]])
        self.assertEqual(6, len(list((self.out / "shots").iterdir())))
        self.assertEqual([0], [chapter["first"] for chapter in take["chapters"]])

    def test_given_a_click_when_recording_then_its_box_and_the_cursor_before_it_are_stored(self):
        take = self.play(FakeStage(), Show("A", "team"), Click("A", "One"), Click("A", "Two", caption="Second"))
        first, second = take["shots"][1:]
        self.assertEqual({"x": 100, "y": 200, "width": 40, "height": 20}, first["target"])
        self.assertEqual([640, 310], first["cursor"], "the cursor starts in the middle of the picture")
        self.assertEqual([120, 210], second["cursor"])
        self.assertEqual("Second", second["caption"])

    def test_given_a_text_when_filling_then_each_word_gives_one_shot(self):
        stage = FakeStage()
        take = self.play(stage, Fill("A", "Reason", "forced off the track"))
        self.assertEqual(["type"] * 4, [shot["kind"] for shot in take["shots"]])
        self.assertEqual(["forced", " off", " the", " track"], [call[2] for call in stage.calls if call[0] == "type"])

    def test_given_a_menu_when_choosing_then_opening_each_option_and_closing_are_shown(self):
        take = self.play(FakeStage(), Choose("A", "Drivers", ("Marlow", "Hawke"), several=True), Choose("A", "Race", ("MD1",)))
        self.assertEqual(6, len(take["shots"]), "open, two options, close; open, option")

    def test_given_a_missing_answer_when_recording_then_the_step_is_named_and_no_take_is_left(self):
        step = Click("A", "Confirm lineup", expect="Lineup confirmed")
        with self.assertRaises(StepFailed) as failed:
            self.play(FakeStage("Something else"), step)
        self.assertIs(step, failed.exception.step)
        self.assertIn("Lineup confirmed", str(failed.exception))
        self.assertTrue(failed.exception.screenshot.exists())
        self.assertFalse((self.out / "take.json").exists())

    def test_given_an_answer_that_was_already_there_when_recording_then_the_step_fails(self):
        with self.assertRaises(StepFailed):
            self.play(FakeStage(), Submit("A", expect="start"))

    def test_given_a_missing_button_when_recording_then_step_chapter_and_picture_are_named(self):
        stage = FakeStage()
        stage.click = lambda *_: (_ for _ in ()).throw(TimeoutError("no such button"))
        step = Click("A", "Confirm lineup")
        with self.assertRaises(StepFailed) as failed:
            self.play(stage, step)
        self.assertIs(step, failed.exception.step)
        for part in ("One", "Confirm lineup", "no such button", str(failed.exception.screenshot)):
            self.assertIn(part, str(failed.exception))
        self.assertTrue(failed.exception.screenshot.exists())

    def test_given_a_picture_that_does_not_load_when_recording_then_the_step_fails_and_names_it(self):
        stage = FakeStage()
        stage.missing = ["/attachments/1/lineup.png"]
        with self.assertRaisesRegex(StepFailed, "/attachments/1/lineup.png did not load") as failed:
            self.play(stage, Show("A", "team"))
        self.assertTrue(failed.exception.screenshot.exists())

    def test_given_a_failure_offstage_when_recording_then_the_step_is_named_even_without_a_picture(self):
        def refuse(admin):
            raise ValueError("refused")
        stage = FakeStage()
        stage.shot = lambda *_: (_ for _ in ()).throw(RuntimeError("no page"))
        with self.assertRaisesRegex(StepFailed, "Offstage.*refused"):
            self.play(stage, Offstage(refuse))

    def test_given_a_picture_of_an_older_failure_when_recording_succeeds_then_it_is_gone(self):
        with self.assertRaises(StepFailed) as failed:
            self.play(FakeStage(), Click("A", "X", expect="never"))
        self.play(FakeStage(), Show("A", "team"))
        self.assertFalse(failed.exception.screenshot.exists())

    def test_given_an_older_take_when_a_new_one_fails_then_the_older_one_is_kept(self):
        self.play(FakeStage(), Show("A", "team"))
        with self.assertRaises(StepFailed):
            self.play(FakeStage(), Click("A", "X", expect="never"))
        self.assertTrue((self.out / "take.json").exists())
        self.assertEqual(1, len(list((self.out / "shots").iterdir())))

    def test_given_a_changed_caption_when_refreshing_then_the_take_gets_it_without_a_new_recording(self):
        def guide(*steps):
            return Guide("lineup", "New title", ("Fact",), (Chapter("One", steps),), None, ("Bye",), "About", "Do it", "Done")
        take = self.play(FakeStage(), Show("A", "team"), Fill("A", "Reason", "two words", caption="Old"))
        fresh = refreshed(take, guide(Show("A", "team", hold=4), Fill("A", "Reason", "two words", caption="New")))
        self.assertEqual([(None, 4), ("New", None), ("New", None)], [(shot["caption"], shot["hold"]) for shot in fresh["shots"]])
        after = refreshed(take, guide(Show("A", "team"), Fill("A", "Reason", "two words", after="Done")))
        self.assertEqual([None, None, "Done"], [shot["after"] for shot in after["shots"]], "only the last still of a step has the result")
        self.assertEqual("New title", fresh["title"])
        with self.assertRaisesRegex(ValueError, "record it again"):
            refreshed(take, guide(Show("A", "team"), Fill("A", "Reason", "other words")))

    def test_given_an_open_dialog_when_the_time_changes_then_it_is_refused(self):
        stage = FakeStage()
        stage.open_dialog = True
        with self.assertRaisesRegex(StepFailed, "dialog"):
            self.play(stage, SetTime("2027-03-18T19:00:00Z"))


if __name__ == "__main__":
    unittest.main()
