"""Builds a guide's video and the texts for YouTube from its take."""

import concurrent.futures
import json
import pathlib
import shutil
import subprocess
import tempfile

from guides import timeline
from guides.recorder import refreshed

FPS, WORKERS = 30, 3
PAGE = pathlib.Path(__file__).with_name("stage.html")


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
        encode(paths, runs, done / (name + ".mp4"))
        (done / "chapters.txt").write_text(chapters)
        (done / (name + ".srt")).write_text(line.srt())
        (done / "youtube.txt").write_text("%s | Community Team Cup\n\n%s\n\n%s" % (take["title"], "\n".join(take["facts"]), chapters))
        _ffmpeg("-i", paths[0], "-vf", "scale=1280:720", "-frames:v", 1, done / "thumbnail.png")
        captions = line.captions()
        for n, (_, end, _) in enumerate(captions):
            _ffmpeg("-ss", "%.3f" % (end - 0.2), "-i", done / (name + ".mp4"), "-frames:v", 1, "-vf", "scale=640:-1", work / ("sheet%03d.png" % n))
        _ffmpeg("-i", work / "sheet%03d.png", "-vf", "tile=4x%d" % -(-len(captions) // 4), "-frames:v", 1, done / "contact-sheet.png")
        for path in done.iterdir():
            shutil.move(path, folder / path.name)
    return folder / (name + ".mp4")
