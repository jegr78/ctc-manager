"""When each still of a take is shown, how far it is enlarged and which caption stands below it."""

import dataclasses

TITLE, FACTS, CLOSING = 3, 7, 6
MOVE, SETTLE, WORD = 0.6, 0.9, 0.35
MAX_ZOOM = 2.0
MARGIN = 16
QUESTIONS = "Questions? Ask in your Private Team Channel."
ZOOM, RING = 0.5, 0.3


@dataclasses.dataclass
class Scene:
    kind: str
    seconds: float
    start: float = 0
    caption: str = None
    shot: dict = None
    zoom: dict = None
    number: int = None

    @property
    def end(self):
        return self.start + self.seconds


def reading_time(caption):
    return max(2.5, 0.38 * len(caption.split()) + 0.8)


def zoom_box(focus, width, height, area=None):
    """The part of the picture to show: the focus with a margin, in the picture's shape and inside `area` if it fits there."""
    wide = max(focus["width"] + 2 * MARGIN, (focus["height"] + 2 * MARGIN) * width / height, width / MAX_ZOOM)
    if wide >= width:
        return {"x": 0, "y": 0, "width": width, "height": height}
    high = wide * height / width
    if not area or wide > area["width"] or high > area["height"]:
        area = {"x": 0, "y": 0, "width": width, "height": height}
    x = focus["x"] + focus["width"] / 2 - wide / 2
    y = focus["y"] + focus["height"] / 2 - high / 2
    return {"x": min(max(x, area["x"]), area["x"] + area["width"] - wide),
            "y": min(max(y, area["y"]), area["y"] + area["height"] - high), "width": wide, "height": high}


def _ease(share):
    share = min(max(share, 0), 1)
    return share * share * (3 - 2 * share)


def _between(start, end, share):
    share = _ease(share)
    return [round(a + (b - a) * share, 1) for a, b in zip(start, end)]


def _middle(box):
    return [box["x"] + box["width"] / 2, box["y"] + box["height"] / 2]


def _around(*boxes):
    left, top = min(box["x"] for box in boxes), min(box["y"] for box in boxes)
    return {"x": left, "y": top, "width": max(box["x"] + box["width"] for box in boxes) - left,
            "height": max(box["y"] + box["height"] for box in boxes) - top}


def _still(shot, cursor):
    """The shot's picture without its click."""
    return {**shot, "target": None, "cursor": cursor}


def _clock(seconds):
    return "%d:%02d" % divmod(int(seconds), 60)


def _srt_time(seconds):
    millis = round(seconds * 1000)
    return "%02d:%02d:%02d,%03d" % (millis // 3600000, millis // 60000 % 60, millis // 1000 % 60, millis % 1000)


class Timeline:
    def __init__(self, take, scenes):
        self.take, self.scenes = take, scenes

    @property
    def seconds(self):
        return self.scenes[-1].end

    def chapters(self):
        starts = {scene.number: scene.start for scene in reversed(self.scenes)}
        found = [(0, "Who, where, until when")] + [(starts[c["first"]], c["title"]) for c in self.take["chapters"]]
        for (start, title), (after, _) in zip(found, found[1:] + [(self.seconds, "")]):
            if int(after) - int(start) < 10:
                raise ValueError("Chapter %r is shorter than the 10 seconds YouTube requires" % title)
        return found

    def chapters_text(self):
        return "".join("%s %s\n" % (_clock(start), title) for start, title in self.chapters())

    def frame(self, second):
        """What the picture shows at that second."""
        index = next((n for n, scene in enumerate(self.scenes) if second < scene.end - 1e-9), len(self.scenes) - 1)
        scene, take = self.scenes[index], self.take
        if scene.kind != "shot":
            title, lines, foot = {"title": (take["title"], [], ""), "facts": ("Who, where, until when", take["facts"], ""),
                                  "closing": ("Remember", take["closing"], QUESTIONS)}[scene.kind]
            return {"card": {"over": "Community Team Cup", "title": title, "lines": list(lines), "foot": foot}}
        shot, passed = scene.shot, second - scene.start
        before = self.scenes[index - 1] if self.scenes[index - 1].kind == "shot" else None
        cursor, ring, file, since = shot["cursor"], 0, shot["file"], passed
        if shot["target"]:
            aim = _middle(shot["target"])
            since = passed - MOVE
            cursor = _between(cursor, aim, passed / MOVE)
            ring = max(0, 1 - since / RING) if since >= 0 else 0
            if since < 0 and before:
                file = before.shot["file"]
        old = before.zoom if before else scene.zoom
        share = _ease(since / ZOOM)
        zoom = {key: round(old[key] + (scene.zoom[key] - old[key]) * share, 2) for key in scene.zoom}
        return {"file": file, "zoom": zoom, "cursor": cursor, "ring": round(ring, 2), "caption": scene.caption, "width": take["width"]}

    def captions(self):
        spans = []
        for scene in self.scenes:
            if scene.caption and spans and spans[-1][2] == scene.caption and spans[-1][1] == scene.start:
                spans[-1][1] = scene.end
            elif scene.caption:
                spans.append([scene.start, scene.end, scene.caption])
        return spans

    def srt(self):
        return "\n".join("%d\n%s --> %s\n%s\n" % (n, _srt_time(start), _srt_time(end), text)
                         for n, (start, end, text) in enumerate(self.captions(), 1))


def build(take):
    shots, scenes = take["shots"], [Scene("title", TITLE), Scene("facts", FACTS)]
    caption, group = None, []

    def close():
        """The last still of a caption waits until the caption can be read."""
        if group and caption:
            group[-1].seconds += max(0, reading_time(caption) - sum(scene.seconds for scene in group))
        group.clear()

    for n, shot in enumerate(shots):
        fresh = shot["caption"] and shot["caption"] != caption
        if fresh:
            close()
            caption = shot["caption"]
        seconds = WORD if shot["kind"] == "type" else MOVE + SETTLE if shot["target"] else SETTLE
        last_word = shot["kind"] == "type" and (n + 1 == len(shots) or shots[n + 1]["kind"] != "type")
        if shot["target"] and n:
            scenes[-1].zoom = zoom_box(_around(shots[n - 1]["focus"], shot["target"]), take["width"], take["height"], shots[n - 1]["area"])
        if fresh and n and shot["kind"] != "show":
            scenes.append(Scene("shot", reading_time(caption), caption=caption, shot=_still(shots[n - 1], shot["cursor"]), zoom=scenes[-1].zoom, number=n))
            group.append(scenes[-1])
        scene = Scene("shot", max(seconds + (SETTLE if last_word else 0), shot["hold"] or 0), caption=caption, shot=shot,
                      zoom=zoom_box(shot["focus"], take["width"], take["height"], shot["area"]), number=n)
        scenes.append(scene)
        group.append(scene)
        if shot["after"]:
            close()
            caption = shot["after"]
            scenes.append(Scene("shot", reading_time(caption), caption=caption, zoom=scene.zoom,
                                shot=_still(shot, _middle(shot["target"]) if shot["target"] else shot["cursor"]), number=n))
    close()
    scenes.append(Scene("closing", CLOSING))
    for before, after in zip(scenes, scenes[1:]):
        after.start = before.end
    return Timeline(take, scenes)
