import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from guides import render, timeline  # noqa: E402

CHAT = {"x": 312, "y": 0, "width": 968, "height": 620}
FOCUS = {"x": 400, "y": 300, "width": 500, "height": 200}


def shot(kind="click", caption=None, hold=None, focus=FOCUS, after=None):
    target = {"x": 500, "y": 400, "width": 100, "height": 30} if kind == "click" else None
    return {"file": "shots/0000.png", "kind": kind, "who": "A", "caption": caption, "after": after, "hold": hold, "area": CHAT, "target": target, "cursor": [640, 310], "focus": focus}


def take(*shots, firsts=(0,)):
    return {"name": "lineup", "title": "How to submit your lineup", "facts": ["Who"], "closing": ["Bye"], "width": 1280, "height": 620,
            "chapters": [{"title": "Part %d" % (n + 1), "first": first} for n, first in enumerate(firsts)], "shots": list(shots)}


class GuideTimelineTest(unittest.TestCase):

    def test_given_captions_when_timing_then_they_stay_long_enough_to_read(self):
        self.assertEqual(2.5, timeline.reading_time("Choose your drivers"))
        self.assertAlmostEqual(8.4, timeline.reading_time(" ".join(["word"] * 20)))

    def test_given_shots_when_building_then_they_follow_each_other_without_gap_or_overlap(self):
        t = timeline.build(take(shot(caption="Choose your drivers"), shot("type"), shot(), shot(caption=" ".join(["word"] * 20))))
        self.assertEqual(0, t.scenes[0].start)
        for before, after in zip(t.scenes, t.scenes[1:]):
            self.assertAlmostEqual(before.end, after.start)
        self.assertEqual(["title", "facts", *["shot"] * 5, "closing"], [scene.kind for scene in t.scenes])
        self.assertEqual((3, 7, 6), (t.scenes[0].seconds, t.scenes[1].seconds, t.scenes[-1].seconds))

    def test_given_a_caption_over_several_shots_when_building_then_it_stays_until_the_next_one(self):
        t = timeline.build(take(shot(caption="First one"), shot("type"), shot(caption="Second one")))
        shots = [scene for scene in t.scenes if scene.kind == "shot"]
        self.assertEqual(["First one", "First one", "Second one", "Second one"], [scene.caption for scene in shots])
        self.assertGreaterEqual(shots[1].end - shots[0].start, 2.5)

    def test_given_a_captioned_click_when_building_then_the_caption_can_be_read_before_the_click(self):
        first, second = shot("show"), shot(caption="Click Enter lineup", after="The list is open")
        first["file"], second["file"] = "a.png", "b.png"
        t = timeline.build(take(first, second))
        lead, click, result = [scene for scene in t.scenes if scene.caption]
        self.assertGreaterEqual(lead.seconds, 2.5)
        self.assertEqual(("a.png", "Click Enter lineup"), (t.frame(lead.start)["file"], t.frame(lead.start)["caption"]))
        self.assertEqual("b.png", t.frame(click.start + 0.7)["file"])
        self.assertEqual(("b.png", "The list is open"), (t.frame(result.start)["file"], t.frame(result.start)["caption"]))
        self.assertGreaterEqual(result.seconds, 2.5)

    def test_given_a_hold_when_building_then_the_shot_stays_at_least_that_long(self):
        t = timeline.build(take(shot(hold=9)))
        self.assertGreaterEqual(t.scenes[2].seconds, 9)

    def test_given_chapters_when_writing_them_then_youtube_accepts_the_list(self):
        t = timeline.build(take(*[shot(caption=" ".join(["word%d" % n] * 20)) for n in range(6)], firsts=(0, 2, 4)))
        lines = t.chapters_text().splitlines()
        self.assertEqual("0:00 Who, where, until when", lines[0])
        self.assertEqual(4, len(lines))
        starts = [int(line.split()[0].split(":")[0]) * 60 + int(line.split()[0].split(":")[1]) for line in lines]
        self.assertTrue(all(after - before >= 10 for before, after in zip(starts, starts[1:])), starts)

    def test_given_waiting_stills_when_writing_chapters_then_each_starts_with_its_own_first_caption(self):
        t = timeline.build(take(*[shot(caption="Step %d" % n, hold=6) for n in range(6)], firsts=(0, 2, 4)))
        starts = {scene.caption: scene.start for scene in reversed(t.scenes) if scene.caption}
        self.assertEqual([0, starts["Step 0"], starts["Step 2"], starts["Step 4"]], [start for start, _ in t.chapters()])

    def test_given_short_chapters_when_building_then_it_is_refused(self):
        with self.assertRaisesRegex(ValueError, "Part 1.*10 seconds"):
            timeline.build(take(shot(), shot(), shot(), firsts=(0, 1, 2))).chapters_text()

    def test_given_captions_when_writing_subtitles_then_they_are_numbered_and_timed(self):
        t = timeline.build(take(shot(caption="First one"), shot("type"), shot(caption="Second one")))
        blocks = t.srt().strip().split("\n\n")
        self.assertEqual(2, len(blocks))
        self.assertRegex(blocks[0], r"^1\n00:00:10,000 --> 00:00:\d\d,\d{3}\nFirst one$")
        self.assertTrue(blocks[1].startswith("2\n"))

    def test_given_an_area_when_zooming_then_the_box_stays_inside_and_within_the_stills_pixels(self):
        box = timeline.zoom_box({"x": 1200, "y": -50, "width": 200, "height": 100}, 1280, 620)
        chat = timeline.zoom_box({"x": 330, "y": 300, "width": 400, "height": 400}, 1280, 620, CHAT)
        self.assertGreaterEqual(chat["x"], 312, "the channel list is not cut")
        self.assertGreaterEqual(box["x"], 0)
        self.assertGreaterEqual(box["y"], 0)
        self.assertLessEqual(box["x"] + box["width"], 1280)
        self.assertLessEqual(box["y"] + box["height"], 620)
        self.assertAlmostEqual(1280 / 620, box["width"] / box["height"])
        self.assertGreaterEqual(box["width"], 1280 / 2, "a still has three pixels per point and the video shows 1.5 at full size")
        self.assertEqual({"x": 0, "y": 0, "width": 1280, "height": 620}, timeline.zoom_box({"x": 0, "y": 0, "width": 1280, "height": 600}, 1280, 620))

    def test_given_a_click_when_drawing_then_the_cursor_travels_on_the_old_picture_and_the_new_one_follows(self):
        first, second = shot("show"), shot("click")
        first["file"], second["file"] = "a.png", "b.png"
        t = timeline.build(take(first, second))
        start = t.scenes[3].start
        frames = [t.frame(start + seconds) for seconds in (0, 0.3, 0.7, 1.4)]
        self.assertEqual(["a.png", "a.png", "b.png", "b.png"], [frame["file"] for frame in frames])
        self.assertEqual([640, 310], frames[0]["cursor"])
        self.assertTrue(550 < frames[1]["cursor"][0] < 640)
        self.assertEqual([550, 415], frames[2]["cursor"])
        self.assertGreater(frames[2]["ring"], 0)
        self.assertEqual(0, frames[3]["ring"])

    def test_given_the_cards_when_drawing_then_they_carry_title_facts_and_closing(self):
        t = timeline.build(take(shot("show")))
        self.assertEqual("How to submit your lineup", t.frame(0)["card"]["title"])
        self.assertEqual(["Who"], t.frame(4)["card"]["lines"])
        self.assertEqual(["Bye"], t.frame(t.seconds - 0.1)["card"]["lines"])
        self.assertEqual("Questions? Ask in your Private Team Channel.", t.frame(t.seconds - 0.1)["card"]["foot"])

    @unittest.skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
    def test_given_many_short_pictures_when_encoding_then_the_last_one_starts_on_time(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = pathlib.Path(folder)
            for name, color in (("a", "black"), ("b", "white")):
                subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=%s:s=64x64" % color, "-frames:v", "1", str(folder / (name + ".jpg"))], check=True)
            black, white = folder / "a.jpg", folder / "b.jpg"
            render.encode([black] * 60 + [white], [1] * 60 + [30], folder / "v.mp4")
            light = subprocess.run(["ffmpeg", "-v", "error", "-i", str(folder / "v.mp4"), "-vf", "scale=1:1", "-f", "rawvideo", "-pix_fmt", "gray", "-"],
                                   check=True, capture_output=True).stdout
            self.assertEqual(90, len(light))
            self.assertEqual(60, next(n for n, value in enumerate(light) if value > 128))

    @unittest.skipUnless(shutil.which("ffmpeg"), "needs ffmpeg")
    def test_given_a_loud_short_track_when_adding_music_then_it_is_quiet_loops_and_keeps_the_length(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = pathlib.Path(folder)
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=black:s=64x64:r=30:d=12", str(folder / "silent.mp4")], check=True)
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=440:d=5", str(folder / "Song - Band.mp3")], check=True)
            render.add_music(folder / "silent.mp4", folder / "Song - Band.mp3", 12, folder / "v.mp4")
            self.assertAlmostEqual(render.MUSIC_LUFS, render.loudness(folder / "v.mp4"), delta=1.5)
            length = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(folder / "v.mp4")],
                                    check=True, capture_output=True, text=True).stdout
            self.assertAlmostEqual(12, float(length), delta=0.1)

    def test_given_the_music_folder_when_looking_then_the_only_track_is_taken_and_two_are_refused(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = pathlib.Path(folder)
            self.assertIsNone(render.music(folder / "music"))
            (folder / "Song - Band.mp3").touch()
            self.assertEqual(folder / "Song - Band.mp3", render.music(folder))
            self.assertEqual("Song - Band", render.credit(folder / "Song - Band.mp3"))
            (folder / "credit.txt").write_text("YT Audio Library\n")
            self.assertEqual("Song - Band, YT Audio Library", render.credit(folder / "Song - Band.mp3"))
            (folder / "Other - Band.mp3").touch()
            with self.assertRaisesRegex(ValueError, "one track"):
                render.music(folder)


if __name__ == "__main__":
    unittest.main()
