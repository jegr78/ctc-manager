"""In-memory Discord guild of the matchday simulation."""

import copy
import datetime
import json
import pathlib
import re
import threading

HERE = pathlib.Path(__file__).parent
DEFAULT_GUILD = "guild.json"
ADMINISTRATOR = 1 << 3
VIEW_CHANNEL = 1 << 10
THREAD_TYPES = {10, 11, 12}


class State:
    def __init__(self, guild=DEFAULT_GUILD):
        if not re.fullmatch(r"[a-z-]+\.json", guild) or not (HERE / guild).is_file():
            raise ValueError("No guild file %r beside the stand-in" % guild)
        self.guild_file = HERE / guild
        self.lock = threading.RLock()
        self.reset()

    def reset(self):
        with self.lock:
            self.guild = json.loads(self.guild_file.read_text())
            for channel in self.guild["channels"]:
                channel.setdefault("guild_id", self.guild["id"])
                channel.setdefault("permission_overwrites", None)
            for channel in self.guild["channels"]:
                if channel["permission_overwrites"] is None:
                    channel["permission_overwrites"] = self.category_overwrites(channel.get("parent_id"))
            self.counter = 0
            self.clock = 0
            self.offset = datetime.timedelta()
            self.log = []
            self.messages = {}
            self.webhooks = {}
            self.attachments = {}
            self.commands = []
            self.interactions = {}

    def snowflake(self):
        with self.lock:
            self.counter += 1
            return str(1_100_000_000_000_000_000 + self.counter)

    def now(self):
        return datetime.datetime.now(datetime.timezone.utc) + self.offset

    def set_now(self, instant):
        with self.lock:
            self.offset = instant - datetime.datetime.now(datetime.timezone.utc)

    def timestamp(self):
        """A strictly increasing ISO-8601 instant, so archive cursors never tie."""
        with self.lock:
            self.clock += 1
            return (datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
                    + datetime.timedelta(milliseconds=self.clock)).isoformat(timespec="milliseconds").replace("+00:00", "Z")

    def category_overwrites(self, parent_id):
        parent = self.channel(parent_id) if parent_id else None
        return copy.deepcopy(parent.get("permission_overwrites") or []) if parent else []

    def record(self, method, path, query, body):
        with self.lock:
            self.log.append({"method": method, "path": path, "query": query, "body": body})

    def channel(self, channel_id):
        return next((c for c in self.guild["channels"] if c["id"] == channel_id), None)

    def channel_copy(self, channel_id):
        with self.lock:
            return copy.deepcopy(self.channel(channel_id))

    def member(self, user_id):
        return next((m for m in self.guild["members"] if m["id"] == user_id), None)

    def bot(self):
        return next(m for m in self.guild["members"] if m.get("bot"))

    def can_view(self, member, channel):
        if channel["type"] in THREAD_TYPES and channel.get("parent_id"):
            parent = self.channel(channel["parent_id"])
            return parent is not None and self.can_view(member, parent)
        if member["id"] == self.guild.get("owner_id"):
            return True
        roles = {r["id"]: int(r["permissions"]) for r in self.guild["roles"]}
        permissions = roles.get(self.guild["id"], 0)
        for role in member["roles"]:
            permissions |= roles.get(role, 0)
        if permissions & ADMINISTRATOR:
            return True
        overwrites = channel.get("permission_overwrites") or []
        everyone = next((o for o in overwrites if o["id"] == self.guild["id"]), None)
        if everyone:
            permissions = (permissions & ~int(everyone["deny"])) | int(everyone["allow"])
        allow = deny = 0
        for overwrite in overwrites:
            if int(overwrite["type"]) == 0 and overwrite["id"] in member["roles"]:
                allow |= int(overwrite["allow"])
                deny |= int(overwrite["deny"])
        permissions = (permissions & ~deny) | allow
        mine = next((o for o in overwrites if int(o["type"]) == 1 and o["id"] == member["id"]), None)
        if mine:
            permissions = (permissions & ~int(mine["deny"])) | int(mine["allow"])
        return bool(permissions & VIEW_CHANNEL)

    def is_admin(self, member):
        if member["id"] == self.guild.get("owner_id"):
            return True
        roles = {r["id"]: int(r["permissions"]) for r in self.guild["roles"]}
        return any(roles.get(role, 0) & ADMINISTRATOR for role in member["roles"])

    def add_message(self, channel_id, content="", embeds=None, attachments=None, components=None, author=None,
                    ephemeral_for=None, nonce=None):
        with self.lock:
            message = {"id": self.snowflake(), "channel_id": channel_id, "content": content or "",
                       "embeds": embeds or [], "attachments": attachments or [], "components": components or [],
                       "author": author or {"id": self.bot()["id"], "username": self.bot()["username"], "bot": True},
                       "nonce": nonce, "timestamp": self.now().isoformat(timespec="milliseconds")}
            if ephemeral_for:
                message["ephemeral_for"] = ephemeral_for
                message["flags"] = 64
            self.messages.setdefault(channel_id, []).append(message)
            return message

    def find_message(self, message_id):
        with self.lock:
            for messages in self.messages.values():
                for message in messages:
                    if message["id"] == message_id:
                        return message
            return None

    def visible_state(self, member_id):
        with self.lock:
            member = self.member(member_id)
            if member is None:
                return None
            channels = [copy.deepcopy(c) for c in self.guild["channels"] if self.can_view(member, c)]
            messages = {}
            for channel in channels:
                messages[channel["id"]] = [m for m in self.messages.get(channel["id"], [])
                                           if m.get("ephemeral_for") in (None, member_id)]
            return {"guild": {"id": self.guild["id"], "name": self.guild["name"]},
                    "me": {"id": member["id"], "username": member["username"], "admin": self.is_admin(member)},
                    "now": self.now().isoformat(timespec="milliseconds"),
                    "members": [{"id": m["id"], "username": m["username"], "bot": m.get("bot", False), "color": m.get("color")}
                                for m in self.guild["members"]],
                    "channels": channels, "messages": messages, "commands": copy.deepcopy(self.commands)}
