"""The words of a guide: who does what, what is said about it and what must appear."""

import dataclasses
import typing


@dataclasses.dataclass(frozen=True, eq=False)
class Step:
    """`caption` is shown before the action and during it, `after` once the answer is there."""
    caption: typing.Optional[str] = dataclasses.field(default=None, kw_only=True)
    after: typing.Optional[str] = dataclasses.field(default=None, kw_only=True)
    expect: typing.Optional[str] = dataclasses.field(default=None, kw_only=True)
    hold: typing.Optional[float] = dataclasses.field(default=None, kw_only=True)


@dataclasses.dataclass(frozen=True, eq=False)
class Show(Step):
    who: str
    channel: str


@dataclasses.dataclass(frozen=True, eq=False)
class Command(Step):
    who: str
    channel: str
    text: str


@dataclasses.dataclass(frozen=True, eq=False)
class Click(Step):
    who: str
    label: str


@dataclasses.dataclass(frozen=True, eq=False)
class Choose(Step):
    """Opens a menu and picks options. A menu for several options is closed afterwards."""
    who: str
    menu: str
    options: tuple
    several: bool = False


@dataclasses.dataclass(frozen=True, eq=False)
class Fill(Step):
    who: str
    field: str
    text: str


@dataclasses.dataclass(frozen=True, eq=False)
class Submit(Step):
    who: str


@dataclasses.dataclass(frozen=True, eq=False)
class Say(Step):
    who: str
    channel: str
    text: str


@dataclasses.dataclass(frozen=True, eq=False)
class Offstage(Step):
    """Something management does between the pictures; `call` gets the admin pages."""
    call: typing.Callable


@dataclasses.dataclass(frozen=True, eq=False)
class SetTime(Step):
    instant: str


@dataclasses.dataclass(frozen=True)
class Chapter:
    title: str
    steps: tuple


@dataclasses.dataclass(frozen=True)
class Guide:
    name: str
    title: str
    facts: tuple
    chapters: tuple
    prepare: typing.Optional[typing.Callable]
    closing: tuple
    about: str
    headline: str
    cover: str  # the `after` of the step whose still is on the thumbnail
