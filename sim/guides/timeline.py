"""When each still of a take is shown, how far it is enlarged and which caption stands below it."""

import dataclasses

TITLE, FACTS, CLOSING = 3, 7, 6
MOVE, SETTLE, WORD = 0.6, 0.9, 0.35
MAX_ZOOM = 2.0
MARGIN = 40


@dataclasses.dataclass
class Scene:
    kind: str
    seconds: float
    start: float = 0
    caption: str = None
    shot: dict = None
    zoom: dict = None

    @property
    def end(self):
        return self.start + self.seconds


def reading_time(caption):
    return max(2.5, 0.38 * len(caption.split()) + 0.8)


def zoom_box(focus, width, height):
    """The part of the picture to show: the focus with a margin, in the picture's shape and inside it."""
    wide = max(focus["width"] + 2 * MARGIN, (focus["height"] + 2 * MARGIN) * width / height, width / MAX_ZOOM)
    if wide >= width:
        return {"x": 0, "y": 0, "width": width, "height": height}
    high = wide * height / width
    x = focus["x"] + focus["width"] / 2 - wide / 2
    y = focus["y"] + focus["height"] / 2 - high / 2
    return {"x": min(max(x, 0), width - wide), "y": min(max(y, 0), height - high), "width": wide, "height": high}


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
        shots = [scene for scene in self.scenes if scene.kind == "shot"]
        found = [(0, "Who, where, until when")] + [(shots[c["first"]].start, c["title"]) for c in self.take["chapters"]]
        for (start, title), (after, _) in zip(found, found[1:] + [(self.seconds, "")]):
            if int(after) - int(start) < 10:
                raise ValueError("Chapter %r is shorter than the 10 seconds YouTube requires" % title)
        return found

    def chapters_text(self):
        return "".join("%s %s\n" % (_clock(start), title) for start, title in self.chapters())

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
        if shot["caption"] and shot["caption"] != caption:
            close()
            caption = shot["caption"]
        seconds = WORD if shot["kind"] == "type" else MOVE + SETTLE if shot["target"] else SETTLE
        last_word = shot["kind"] == "type" and (n + 1 == len(shots) or shots[n + 1]["kind"] != "type")
        scene = Scene("shot", max(seconds + (SETTLE if last_word else 0), shot["hold"] or 0), caption=caption, shot=shot,
                      zoom=zoom_box(shot["focus"], take["width"], take["height"]))
        scenes.append(scene)
        group.append(scene)
    close()
    scenes.append(Scene("closing", CLOSING))
    for before, after in zip(scenes, scenes[1:]):
        after.start = before.end
    return Timeline(take, scenes)
