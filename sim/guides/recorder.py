"""Plays a guide and keeps one still per visible change, with the cursor and the clicked place."""

import dataclasses
import json
import re
import shutil

from guides import script

WIDTH, HEIGHT = 1280, 620


class StepFailed(Exception):
    def __init__(self, step, reason, screenshot=None):
        super().__init__("%s: %s" % (step, reason))
        self.step, self.reason, self.screenshot = step, reason, screenshot


def _failure(stage, chapter, step, reason, picture):
    """The failure with its chapter, and a picture of the page if there is one."""
    try:
        stage.shot(getattr(step, "who", None), picture)
    except Exception:
        picture = None
    return StepFailed(step, "%s: %s%s" % (chapter.title, reason, " (see %s)" % picture if picture else ""), picture)


class Recording:
    def __init__(self, stage, folder, admin):
        self.stage, self.folder, self.admin, self.shots, self.step, self.cursor = stage, folder, admin, [], 0, [WIDTH // 2, HEIGHT // 2]
        (folder / "shots").mkdir(parents=True)

    def keep(self, step, kind, target=None):
        missing = self.stage.missing_pictures(step.who)
        if missing:
            raise StepFailed(step, "%s did not load" % ", ".join(missing))
        name = "shots/%04d.png" % len(self.shots)
        self.stage.shot(step.who, self.folder / name)
        self.shots.append({"file": name, "kind": kind, "step": self.step, "who": step.who, "target": target,
                           "cursor": list(self.cursor), "focus": self.stage.focus(step.who), "area": self.stage.area(step.who)})
        if target:
            self.cursor = [target["x"] + target["width"] / 2, target["y"] + target["height"] / 2]

    def answered(self, step, before, expect):
        if not self.stage.wait(step.who, expect, before):
            raise StepFailed(step, "%r did not appear" % expect)

    def press(self, step, kind, name, expect=None):
        target, before = self.stage.box(step.who, kind, name), self.stage.text(step.who)
        self.stage.click(step.who, kind, name)
        self.answered(step, before, expect)
        self.keep(step, "click", target)

    def write(self, step, field, text):
        for word in re.findall(r"\s*\S+", text):
            self.stage.type(step.who, field, word)
            self.keep(step, "type")

    def play(self, step):
        match step:
            case script.Show():
                self.stage.show(step.who, step.channel)
                self.answered(step, None, step.expect)
                self.keep(step, "show")
            case script.Command():
                self.stage.show(step.who, step.channel)
                self.keep(step, "show")
                self.write(step, None, step.text)
                before = self.stage.text(step.who)
                self.stage.enter(step.who)
                self.answered(step, before, step.expect)
                self.keep(step, "enter")
            case script.Click():
                self.press(step, "button", step.label, step.expect)
            case script.Submit():
                self.press(step, "submit", None, step.expect)
            case script.Choose():
                self.press(step, "menu", step.menu)
                for option in step.options:
                    self.press(step, "option", option, None if step.several else step.expect)
                if step.several:
                    self.press(step, "menu", step.menu, step.expect)
            case script.Fill():
                self.write(step, step.field, step.text)
            case script.Say():
                before = self.stage.text(step.who)
                self.stage.say(step.who, step.channel, step.text)
                self.answered(step, before, step.expect)
                self.keep(step, "say")
            case script.Offstage():
                step.call(self.admin)
            case script.SetTime():
                if self.stage.dialog_open():
                    raise StepFailed(step, "the time cannot change while a dialog is open")
                self.stage.set_time(step.instant)


def _actions(guide):
    """What the guide does, without captions, waiting times and calls behind the scenes."""
    hidden = {"caption", "after", "hold", "expect", "call"}
    return [[type(step).__name__] + [value if not isinstance(value, tuple) else list(value) for value in
                                     (getattr(step, field.name) for field in dataclasses.fields(step) if field.name not in hidden)]
            for chapter in guide.chapters for step in chapter.steps]


def _words(guide):
    return {"title": guide.title, "facts": list(guide.facts), "closing": list(guide.closing)}


def refreshed(take, guide):
    """The take with the guide's present captions, waiting times and cards."""
    if take["actions"] != _actions(guide) or len(take["chapters"]) != len(guide.chapters):
        raise ValueError("The actions of %s changed, record it again" % guide.name)
    steps = [step for chapter in guide.chapters for step in chapter.steps]
    last = {shot["step"]: n for n, shot in enumerate(take["shots"])}
    return {**take, **_words(guide), "chapters": [{**old, "title": new.title} for old, new in zip(take["chapters"], guide.chapters)],
            "shots": [{**shot, "caption": steps[shot["step"]].caption, "hold": steps[shot["step"]].hold,
                       "after": steps[shot["step"]].after if last[shot["step"]] == n else None} for n, shot in enumerate(take["shots"])]}


def record(guide, stage, out, admin):
    """Writes the take to `out` once every step was answered; an older take stays until then."""
    folder, picture = out.with_name(out.name + ".new"), out.with_name(out.name + "-failed.png")
    picture.unlink(missing_ok=True)
    shutil.rmtree(folder, ignore_errors=True)
    recording, chapters = Recording(stage, folder, admin), []
    try:
        for chapter in guide.chapters:
            chapters.append({"title": chapter.title, "first": len(recording.shots)})
            for step in chapter.steps:
                try:
                    recording.play(step)
                except Exception as failure:
                    raise _failure(stage, chapter, step, getattr(failure, "reason", failure), picture) from failure
                recording.step += 1
    except BaseException:
        shutil.rmtree(folder)
        raise
    take = refreshed({
        "name": guide.name, **_words(guide), "actions": _actions(guide), "chapters": chapters,
        "width": WIDTH, "height": HEIGHT, "shots": recording.shots}, guide)
    (folder / "take.json").write_text(json.dumps(take, indent=1))
    shutil.rmtree(out, ignore_errors=True)
    folder.rename(out)
    return out
