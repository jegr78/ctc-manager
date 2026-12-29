"""Builds a guide's video and the texts for YouTube from its take."""

import concurrent.futures
import json
import pathlib
import re
import shutil
import subprocess
import tempfile

from guides import timeline, youtube
from guides.recorder import refreshed

FPS, WORKERS = 30, 3
MUSIC_LUFS, FADE_IN, FADE_OUT = -34, 1.5, 4
PAGE = pathlib.Path(__file__).with_name("stage.html")
COVER = pathlib.Path(__file__).with_name("thumbnail.html")


def _draw(work):
    from playwright.sync_api import sync_playwright
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        page = browser.new_page(viewport={"width": 1920, "height": 1080})
        page.goto(PAGE.as_uri())
        for frame, path in work:
            page.evaluate("f => draw(f)", frame)
            page.screenshot(path=path, type="jpeg", quality=95)
        browser.close()


def draw_thumbnail(folder, take, guide, path):
    from playwright.sync_api import sync_playwright
    shot = next(shot for shot in take["shots"] if shot["after"] == guide.cover)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        page = browser.new_page(viewport={"width": 1280, "height": 720})
        page.goto(COVER.as_uri())
        page.evaluate("t => draw(t)", {"file": (folder / shot["file"]).resolve().as_uri(), "focus": shot["focus"], "width": take["width"],
                                       "command": "/" + guide.name, "headline": guide.headline})
        page.screenshot(path=str(path))
        browser.close()


def _ffmpeg(*arguments):
    subprocess.run(["ffmpeg", "-v", "error", "-y", *map(str, arguments)], check=True)


def encode(paths, runs, video):
    """Hands over every frame by itself; ffmpeg's list of pictures rounds short durations and drifts."""
    encoder = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-f", "image2pipe", "-c:v", "mjpeg", "-framerate", str(FPS), "-i", "-", "-c:v", "libx264",
                                "-crf", "18", "-preset", "medium", "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(video)], stdin=subprocess.PIPE)
    with encoder.stdin as pipe:
        for path, run in zip(paths, runs):
            pipe.write(pathlib.Path(path).read_bytes() * run)
    if encoder.wait():
        raise RuntimeError("ffmpeg could not write %s" % video)


def music(folder):
    """The track in the folder, named "Title - Artist.mp3", or None."""
    tracks = sorted(folder.glob("*.mp3"))
    if len(tracks) > 1:
        raise ValueError("%s may hold only one track" % folder)
    return tracks[0] if tracks else None


def credit(track):
    """Title, artist and the source from `credit.txt` beside the track, if there is one."""
    source = track.with_name("credit.txt")
    return track.stem + (", " + source.read_text().strip() if source.exists() else "")


def loudness(path):
    report = subprocess.run(["ffmpeg", "-hide_banner", "-nostats", "-i", str(path), "-map", "0:a", "-af", "ebur128", "-f", "null", "-"],
                            check=True, capture_output=True, text=True).stderr
    return float(re.findall(r"I:\s+(-?[\d.]+) LUFS", report)[-1])


def add_music(silent, track, seconds, video):
    """Lays the track quietly under the whole video. Short tracks repeat."""
    sound = "volume=%.2fdB,afade=t=in:d=%s,afade=t=out:st=%.2f:d=%s" % (MUSIC_LUFS - loudness(track), FADE_IN, seconds - FADE_OUT, FADE_OUT)
    _ffmpeg("-i", silent, "-stream_loop", -1, "-i", track, "-map", "0:v", "-map", "1:a", "-c:v", "copy", "-c:a", "aac", "-b:a", "160k", "-af", sound,
            "-t", "%.3f" % seconds, "-map_metadata", -1, "-movflags", "+faststart", video)


def render(folder, guide):
    take = refreshed(json.loads((folder / "take.json").read_text()), guide)
    line = timeline.build(take)
    chapters = line.chapters_text()
    with tempfile.TemporaryDirectory(dir=folder.parent) as temporary:
        work = pathlib.Path(temporary)
        frames, runs = [], []
        for n in range(round(line.seconds * FPS)):
            frame = line.frame(n / FPS)
            if "file" in frame:
                frame["file"] = (folder / frame["file"]).resolve().as_uri()
            if frames and frames[-1] == frame:
                runs[-1] += 1
            else:
                frames.append(frame)
                runs.append(1)
        paths = [str(work / ("%05d.jpg" % n)) for n in range(len(frames))]
        jobs, size = list(zip(frames, paths)), -(-len(frames) // WORKERS)
        with concurrent.futures.ProcessPoolExecutor(WORKERS) as pool:
            list(pool.map(_draw, [jobs[n:n + size] for n in range(0, len(jobs), size)]))
        name, done = take["name"], work / "done"
        done.mkdir()
        track = music(folder.parent / "music")
        if track:
            encode(paths, runs, work / "silent.mp4")
            add_music(work / "silent.mp4", track, line.seconds, done / (name + ".mp4"))
        else:
            encode(paths, runs, done / (name + ".mp4"))
        (done / (name + ".srt")).write_text(line.srt())
        (done / "title.txt").write_text(youtube.title(guide) + "\n")
        (done / "description.txt").write_text(youtube.description(guide, chapters, credit(track) if track else None))
        draw_thumbnail(folder, take, guide, done / "thumbnail.png")
        captions = line.captions()
        for n, (_, end, _) in enumerate(captions):
            _ffmpeg("-ss", "%.3f" % (end - 0.2), "-i", done / (name + ".mp4"), "-frames:v", 1, "-vf", "scale=640:-1", work / ("sheet%03d.png" % n))
        _ffmpeg("-i", work / "sheet%03d.png", "-vf", "tile=4x%d" % -(-len(captions) // 4), "-frames:v", 1, done / "contact-sheet.png")
        for path in done.iterdir():
            shutil.move(path, folder / path.name)
    return folder / (name + ".mp4")
