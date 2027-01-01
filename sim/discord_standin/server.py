"""Discord stand-in of the matchday simulation: the REST routes CTC calls, the interaction bridge and the view."""

import base64
import argparse
import copy
import datetime
import email.parser
import email.policy
import json
import os
import pathlib
import re
import secrets
import shlex
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from discord_standin.state import DEFAULT_GUILD, State

STATE = State(os.environ.get("CTC_SIM_GUILD") or DEFAULT_GUILD)
VIEW = pathlib.Path(__file__).with_name("view")
STATIC = {"view.js": "text/javascript", "view.css": "text/css",
          "guide.js": "text/javascript", "guide.css": "text/css", "ctc-logo.png": "image/png"}
CTC_URL = {"value": "http://ctc:8080"}
PUBLIC_URL = {"value": "http://discord-standin:8790"}


class Problem(Exception):
    def __init__(self, status, message, code=0):
        super().__init__(message)
        self.status = status
        self.body = {"message": message, "code": code}


def discord_message(reply):
    message = reply or {}
    components = []
    buttons = message.get("buttons") or []
    for row in sorted({b.get("row", 0) for b in buttons}):
        components.append({"type": 1, "components": [{"type": 2, "custom_id": b["id"], "label": b["label"]}
                                                     for b in buttons if b.get("row", 0) == row]})
    selection = message.get("selection")
    if selection:
        components.append({"type": 1, "components": [{
            "type": 3, "custom_id": selection["id"], "placeholder": selection.get("placeholder"),
            "options": [{"label": o["label"], "value": o["value"], "default": o.get("defaultSelected", False),
                         "description": o.get("description")}
                        for o in selection["options"]],
            "min_values": selection.get("minValues", 1), "max_values": selection.get("maxValues", 1)}]})
    embeds = []
    embed = message.get("embed")
    if embed:
        embeds.append({"title": embed["title"], "url": embed.get("url"), "description": embed.get("description"),
                       "fields": [{"name": f["name"], "value": f["value"], "inline": f.get("inline", False)}
                                  for f in embed.get("fields", [])],
                       "footer": {"text": embed["footer"]} if embed.get("footer") else None})
    return message.get("content", ""), embeds, components


def instant(text):
    try:
        return datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))
    except ValueError:
        raise Problem(400, "Invalid Form Body", 50035)


def parse_command(text):
    words = shlex.split(text)
    if not words or not words[0].startswith("/"):
        raise Problem(400, "A command starts with /")
    name, subcommand, values = words[0][1:], None, {}
    for word in words[1:]:
        if ":" in word:
            key, value = word.split(":", 1)
            values[key] = [value]
        elif subcommand is None:
            subcommand = word
    return name, subcommand, values


def forward(interaction):
    return ask_ctc("/sim/discord/interactions", interaction)


def ask_ctc(path, body):
    request = urllib.request.Request(CTC_URL["value"] + path, data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return json.loads(response.read())
    except urllib.error.HTTPError as failure:
        if failure.code == 409:
            raise Problem(409, json.loads(failure.read()).get("error", "Conflict"))
        raise Problem(502, "CTC answered %d" % failure.code)
    except OSError:
        raise Problem(502, "CTC is unreachable")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_GET(self):
        self.handle_any("GET")

    def do_POST(self):
        self.handle_any("POST")

    def do_PATCH(self):
        self.handle_any("PATCH")

    def do_PUT(self):
        self.handle_any("PUT")

    def do_DELETE(self):
        self.handle_any("DELETE")

    def handle_any(self, method):
        url = urllib.parse.urlsplit(self.path)
        self.query = urllib.parse.parse_qs(url.query)
        raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        try:
            self.body, self.files = self.parse_body(raw)
            if url.path.startswith("/api/"):
                STATE.record(method, url.path, url.query, self.body)
            route, match = self.resolve(method, url.path)
            status, payload = route(self, *match.groups())
            self.answer(status, payload)
        except Problem as problem:
            self.answer(problem.status, problem.body)
        except Exception as error:
            sys.stderr.write("stand-in error on %s %s: %r\n" % (method, url.path, error))
            self.answer(500, {"message": "500: Internal Server Error", "code": 0})

    def parse_body(self, raw):
        kind = self.headers.get("Content-Type", "")
        if not raw:
            return None, []
        if kind.startswith("multipart/form-data"):
            parsed = email.parser.BytesParser(policy=email.policy.HTTP).parsebytes(
                b"Content-Type: " + kind.encode() + b"\r\n\r\n" + raw)
            body, files = {}, []
            for part in parsed.iter_parts():
                name = part.get_param("name", header="content-disposition")
                data = part.get_payload(decode=True)
                if name == "payload_json":
                    body = self.json_body(data)
                else:
                    files.append((part.get_filename() or name, part.get_content_type(), data))
            return body, files
        if "json" in kind:
            return self.json_body(raw), []
        return raw.decode(errors="replace"), []

    @staticmethod
    def json_body(raw):
        try:
            return json.loads(raw)
        except ValueError:
            raise Problem(400, "The request body contains invalid JSON.", 50109)

    def query_int(self, key, default, low, high):
        text = self.query.get(key, [str(default)])[0]
        if not text.isdigit() or not low <= int(text) <= high:
            raise Problem(400, "Invalid Form Body", 50035)
        return int(text)

    def answer(self, status, payload):
        if isinstance(payload, (bytes, bytearray)):
            data, kind = bytes(payload), self.content_type
        elif payload is None:
            data, kind = b"", "application/json"
        else:
            data, kind = json.dumps(payload).encode(), "application/json"
        self.send_response(status)
        if data:
            self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def resolve(self, method, path):
        for verb, pattern, route in ROUTES:
            match = pattern.fullmatch(path)
            if verb == method and match:
                return route, match
        raise Problem(404, "404: Not Found")

    @staticmethod
    def host_url():
        return PUBLIC_URL["value"]

    def store_attachments(self, files=None):
        stored = []
        for filename, content_type, data in self.files if files is None else files:
            attachment_id = STATE.snowflake()
            STATE.attachments[attachment_id] = (filename, content_type, data)
            stored.append({"id": attachment_id, "filename": filename, "size": len(data), "content_type": content_type,
                           "url": "%s/attachments/%s/%s" % (self.host_url(), attachment_id,
                                                            urllib.parse.quote(filename))})
        return stored

    def message_image(self, message):
        image = (message or {}).get("image")
        return self.store_attachments([(image["name"], "image/png", base64.b64decode(image["bytes"]))] if image else [])

    def body_value(self, key, default=None):
        return (self.body or {}).get(key, default) if isinstance(self.body, dict) else default

    # Discord REST

    def me(self):
        bot = STATE.bot()
        return 200, {"id": bot["id"], "username": bot["username"], "discriminator": "0", "bot": True}

    def guild(self, guild_id):
        self.require_guild(guild_id)
        return 200, {"id": STATE.guild["id"], "name": STATE.guild["name"], "owner_id": STATE.guild["owner_id"],
                     "roles": STATE.guild["roles"]}

    def roles(self, guild_id):
        self.require_guild(guild_id)
        return 200, STATE.guild["roles"]

    def emojis(self, guild_id):
        self.require_guild(guild_id)
        return 200, []

    def channels(self, guild_id):
        self.require_guild(guild_id)
        with STATE.lock:
            return 200, copy.deepcopy([c for c in STATE.guild["channels"] if c["type"] not in (10, 11, 12)])

    def create_channel(self, guild_id):
        self.require_guild(guild_id)
        channel = {"id": STATE.snowflake(), "guild_id": guild_id, "type": self.body_value("type", 0),
                   "name": self.body_value("name"), "parent_id": self.body_value("parent_id"),
                   "topic": self.body_value("topic"),
                   "permission_overwrites": [
                       {"id": o["id"], "type": int(o.get("type", 0)), "allow": str(o.get("allow", "0")),
                        "deny": str(o.get("deny", "0"))} for o in self.body_value("permission_overwrites", [])]}
        if self.body_value("permission_overwrites") is None:
            channel["permission_overwrites"] = STATE.category_overwrites(channel["parent_id"])
        with STATE.lock:
            STATE.guild["channels"].append(channel)
            return 201, copy.deepcopy(channel)

    def member(self, guild_id, user_id):
        self.require_guild(guild_id)
        member = STATE.member(user_id)
        if member is None:
            raise Problem(404, "Unknown Member", 10007)
        return 200, {"user": {"id": member["id"], "username": member["username"], "bot": member.get("bot", False)},
                     "nick": None, "roles": member["roles"]}

    def members(self, guild_id):
        self.require_guild(guild_id)
        limit, after = self.query_int("limit", 1, 1, 1000), self.query_int("after", 0, 0, 2 ** 63)
        listed = sorted((m for m in STATE.guild["members"] if int(m["id"]) > after), key=lambda m: int(m["id"]))
        return 200, [self.member(guild_id, m["id"])[1] for m in listed[:limit]]

    def add_member_role(self, guild_id, user_id, role_id):
        return self.change_member_role(guild_id, user_id, role_id, True)

    def remove_member_role(self, guild_id, user_id, role_id):
        return self.change_member_role(guild_id, user_id, role_id, False)

    def change_member_role(self, guild_id, user_id, role_id, given):
        self.require_guild(guild_id)
        with STATE.lock:
            member = STATE.member(user_id)
            if member is None:
                raise Problem(404, "Unknown Member", 10007)
            if all(role["id"] != role_id for role in STATE.guild["roles"]):
                raise Problem(404, "Unknown Role", 10011)
            kept = [role for role in member["roles"] if role != role_id]
            if not given:
                member["roles"] = kept
            elif len(kept) == len(member["roles"]):
                member["roles"] = kept + [role_id]
        return 204, None

    def active_threads(self, guild_id):
        self.require_guild(guild_id)
        with STATE.lock:
            return 200, {"threads": copy.deepcopy([c for c in STATE.guild["channels"] if c["type"] in (10, 11, 12)
                                                   and not c["thread_metadata"]["archived"]]), "members": []}

    def get_channel(self, channel_id):
        self.require_channel(channel_id)
        return 200, STATE.channel_copy(channel_id)

    def patch_channel(self, channel_id):
        channel = self.require_channel(channel_id)
        with STATE.lock:
            for key in ("name", "parent_id", "topic", "permission_overwrites", "applied_tags"):
                if isinstance(self.body, dict) and key in self.body:
                    channel[key] = self.body[key]
            if "thread_metadata" in channel:
                if "archived" in self.body and bool(self.body["archived"]) != channel["thread_metadata"]["archived"]:
                    channel["thread_metadata"]["archive_timestamp"] = STATE.timestamp()
                for key in ("archived", "locked"):
                    if isinstance(self.body, dict) and key in self.body:
                        channel["thread_metadata"][key] = self.body[key]
            return 200, copy.deepcopy(channel)

    def put_permission(self, channel_id, target_id):
        channel = self.require_channel(channel_id)
        with STATE.lock:
            overwrites = [o for o in channel.get("permission_overwrites", []) if o["id"] != target_id]
            overwrites.append({"id": target_id, "type": int(self.body_value("type", 0)),
                               "allow": str(self.body_value("allow", "0")), "deny": str(self.body_value("deny", "0"))})
            channel["permission_overwrites"] = overwrites
        return 204, None

    def list_messages(self, channel_id):
        self.require_channel(channel_id)
        limit = self.query_int("limit", 50, 1, 100)
        before = self.query.get("before", [None])[0]
        if before is not None and not before.isdigit():
            raise Problem(400, "Invalid Form Body", 50035)
        with STATE.lock:
            messages = [m for m in STATE.messages.get(channel_id, []) if not m.get("ephemeral_for")
                        and (before is None or int(m["id"]) < int(before))]
        return 200, list(reversed(messages))[:limit]

    def post_message(self, channel_id):
        self.require_channel(channel_id)
        message = STATE.add_message(channel_id, self.body_value("content", ""), self.body_value("embeds"),
                                    self.store_attachments(), self.body_value("components"),
                                    nonce=self.body_value("nonce"))
        return 200, message

    def get_message(self, channel_id, message_id):
        message = STATE.find_message(message_id)
        if message is None or message["channel_id"] != channel_id:
            raise Problem(404, "Unknown Message", 10008)
        return 200, message

    def patch_message(self, channel_id, message_id):
        _, message = self.get_message(channel_id, message_id)
        self.edit(message)
        return 200, message

    def edit(self, message):
        with STATE.lock:
            for key in ("content", "embeds", "components"):
                if isinstance(self.body, dict) and key in self.body:
                    message[key] = self.body[key] if self.body[key] is not None else ([] if key != "content" else "")
            if self.files or self.body_value("attachments") == []:
                message["attachments"] = self.store_attachments()

    def thread_from_message(self, channel_id, message_id):
        parent = self.require_channel(channel_id)
        _, message = self.get_message(channel_id, message_id)
        thread = self.new_thread(parent, self.body_value("name"), message_id)
        message["thread"] = thread
        return 201, thread

    def create_thread(self, channel_id):
        parent = self.require_channel(channel_id)
        thread = self.new_thread(parent, self.body_value("name"))
        starter = self.body_value("message")
        if starter is not None:
            with STATE.lock:
                message = STATE.add_message(thread["id"], starter.get("content", ""), starter.get("embeds"),
                                            self.store_attachments(), starter.get("components"))
                message["id"] = thread["id"]
            thread = dict(thread, message=message)
        if self.body_value("applied_tags"):
            thread["applied_tags"] = self.body_value("applied_tags")
        return 201, thread

    def new_thread(self, parent, name, thread_id=None):
        thread = {"id": thread_id or STATE.snowflake(), "guild_id": STATE.guild["id"], "type": 11, "name": name,
                  "parent_id": parent["id"], "permission_overwrites": [],
                  "thread_metadata": {"archived": False, "locked": False, "archive_timestamp": STATE.timestamp()}}
        with STATE.lock:
            STATE.guild["channels"].append(thread)
        return thread

    def archived_threads(self, channel_id):
        self.require_channel(channel_id)
        limit = self.query_int("limit", 50, 2, 100)
        before = self.query.get("before", [None])[0]
        cursor = None if before is None else instant(before)
        with STATE.lock:
            threads = sorted((c for c in STATE.guild["channels"] if c.get("parent_id") == channel_id
                              and c["type"] in (10, 11, 12) and c["thread_metadata"]["archived"]
                              and (cursor is None or instant(c["thread_metadata"]["archive_timestamp"]) < cursor)),
                             key=lambda c: instant(c["thread_metadata"]["archive_timestamp"]), reverse=True)
            return 200, {"threads": copy.deepcopy(threads[:limit]), "members": [], "has_more": len(threads) > limit}

    def list_webhooks(self, channel_id):
        self.require_channel(channel_id)
        with STATE.lock:
            return 200, [copy.deepcopy(w) for w in STATE.webhooks.values() if w["channel_id"] == channel_id]

    def create_webhook(self, channel_id, creator=None):
        self.require_channel(channel_id)
        webhook_id, token = STATE.snowflake(), secrets.token_urlsafe(24)
        webhook = {"id": webhook_id, "token": token, "channel_id": channel_id, "guild_id": STATE.guild["id"],
                   "name": self.body_value("name", "Webhook"), "type": 1, "user": self.webhook_user(creator or STATE.bot()),
                   "url": "%s/api/webhooks/%s/%s" % (self.host_url(), webhook_id, token)}
        STATE.webhooks[webhook_id] = webhook
        return 200, webhook

    @staticmethod
    def webhook_user(member):
        return {"id": member["id"], "username": member["username"], "bot": member.get("bot", False)}

    def require_webhook(self, webhook_id, token):
        webhook = STATE.webhooks.get(webhook_id)
        if webhook is None or webhook["token"] != token:
            raise Problem(404, "Unknown Webhook", 10015)
        return webhook

    def execute_webhook(self, _version, webhook_id, token):
        webhook = self.require_webhook(webhook_id, token)
        channel_id = self.query.get("thread_id", [webhook["channel_id"]])[0]
        if self.body_value("thread_name"):
            parent = self.require_channel(webhook["channel_id"])
            channel_id = self.new_thread(parent, self.body_value("thread_name"))["id"]
        self.require_channel(channel_id)
        author = {"id": webhook_id, "username": self.body_value("username") or webhook["name"], "bot": True}
        message = STATE.add_message(channel_id, self.body_value("content", ""), self.body_value("embeds"),
                                    self.store_attachments(), self.body_value("components"), author=author)
        message["webhook_id"] = webhook_id
        wait = self.query.get("wait", ["false"])[0] == "true"
        return (200, message) if wait else (204, None)

    def webhook_message(self, _version, webhook_id, token, message_id):
        self.require_webhook(webhook_id, token)
        message = STATE.find_message(message_id)
        if message is None or message.get("webhook_id") != webhook_id:
            raise Problem(404, "Unknown Message", 10008)
        return message

    def get_webhook_message(self, version, webhook_id, token, message_id):
        return 200, self.webhook_message(version, webhook_id, token, message_id)

    def patch_webhook_message(self, version, webhook_id, token, message_id):
        message = self.webhook_message(version, webhook_id, token, message_id)
        self.edit(message)
        return 200, message

    def register_command(self, application_id, guild_id):
        self.require_guild(guild_id)
        commands = self.body if isinstance(self.body, list) else [self.body]
        with STATE.lock:
            for command in commands:
                STATE.commands = [c for c in STATE.commands if c["name"] != command["name"]]
                STATE.commands.append(dict(command, id=STATE.snowflake(), application_id=application_id))
        return 201 if len(commands) == 1 else 200, STATE.commands[-1] if len(commands) == 1 else STATE.commands

    def attachment(self, attachment_id, _filename):
        if attachment_id not in STATE.attachments:
            raise Problem(404, "Unknown Attachment")
        _, self.content_type, data = STATE.attachments[attachment_id]
        return 200, data

    def require_guild(self, guild_id):
        if guild_id != STATE.guild["id"]:
            raise Problem(404, "Unknown Guild", 10004)

    def require_channel(self, channel_id):
        channel = STATE.channel(channel_id)
        if channel is None:
            raise Problem(404, "Unknown Channel", 10003)
        return channel

    # Simulation control and view

    def sim_log(self):
        with STATE.lock:
            return 200, list(STATE.log)

    def sim_reset(self):
        STATE.reset()
        return 204, None

    def sim_guild(self):
        with STATE.lock:
            return 200, {key: copy.deepcopy(STATE.guild[key]) for key in ("id", "name", "owner_id", "application_id", "roles")}

    def sim_clock(self):
        try:
            target = datetime.datetime.fromisoformat(self.body_value("instant", ""))
        except (TypeError, ValueError):
            raise Problem(400, "instant is an ISO-8601 time with an offset")
        if target.tzinfo is None:
            raise Problem(400, "instant is an ISO-8601 time with an offset")
        answer = ask_ctc("/sim/clock", {"instant": target.astimezone(datetime.timezone.utc).isoformat().replace("+00:00", "Z")})
        STATE.set_now(target)
        return 200, answer

    def view_message(self):
        member = self.view_member()
        channel = self.require_channel(self.body_value("channelId"))
        if not STATE.can_view(member, channel):
            raise Problem(403, "Missing Access", 50001)
        content = str(self.body_value("content") or "").strip()
        if not content:
            raise Problem(400, "Cannot send an empty message", 50006)
        return 200, STATE.add_message(channel["id"], content, author={"id": member["id"], "username": member["username"], "bot": False})

    def view_page(self):
        self.content_type = "text/html; charset=utf-8"
        return 200, (VIEW / "index.html").read_bytes()

    def guide_page(self):
        self.content_type = "text/html; charset=utf-8"
        return 200, (VIEW / "guide.html").read_bytes()

    def view_static(self, name):
        if name not in STATIC:
            raise Problem(404, "404: Not Found")
        self.content_type = STATIC[name]
        return 200, (VIEW / name).read_bytes()

    def view_state(self):
        state = STATE.visible_state(self.query.get("as", [""])[0])
        if state is None:
            raise Problem(404, "Unknown Member", 10007)
        if "now" in self.query:
            state["now"] = STATE.now().isoformat(timespec="milliseconds")
        return 200, state

    def view_webhook(self):
        member = self.view_member()
        if not STATE.is_admin(member):
            raise Problem(403, "Missing Permissions", 50013)
        channel_id = self.body_value("channelId")
        existing = next((w for w in STATE.webhooks.values() if w["channel_id"] == channel_id), None)
        if existing:
            return 200, existing
        self.body = {"name": "CTC Manager"}
        return self.create_webhook(channel_id, member)

    def view_interact(self):
        member = self.view_member()
        channel = self.require_channel(self.body_value("channelId"))
        if not STATE.can_view(member, channel):
            raise Problem(403, "Missing Access", 50001)
        kind = self.body_value("kind")
        action, subcommand, values = self.body_value("action"), self.body_value("subcommand"), self.body_value("values", {})
        if kind == "COMMAND" and self.body_value("text"):
            action, subcommand, values = parse_command(self.body_value("text"))
            if not any(c["name"] == action for c in STATE.commands):
                raise Problem(400, "Unknown command /" + action)
        interaction_id = STATE.snowflake()
        with STATE.lock:
            record = {"user": member["id"], "channel": channel["id"], "source": self.body_value("sourceMessageId"),
                      "placeholder": STATE.add_message(channel["id"], "CTC Manager is thinking...",
                                                       ephemeral_for=member["id"])["id"]}
            STATE.interactions[interaction_id] = record
        try:
            reply = forward({"id": interaction_id, "guildId": STATE.guild["id"], "channelId": channel["id"],
                             "userId": member["id"], "userName": member["username"], "kind": kind, "action": action,
                             "values": values, "subcommand": subcommand, "focused": self.body_value("focused")})
        except Exception:
            with STATE.lock:
                self.drop_placeholder(record)
                STATE.interactions.pop(interaction_id, None)
            raise
        with STATE.lock:
            if reply["type"] != "deferred":
                self.drop_placeholder(record)
            if reply["type"] == "failed":
                STATE.interactions.pop(interaction_id, None)
                STATE.add_message(channel["id"], "This interaction failed", ephemeral_for=member["id"])
            if reply["type"] == "private":
                content, embeds, components = discord_message(reply["message"])
                STATE.add_message(channel["id"], content, embeds, self.message_image(reply["message"]), components,
                                  ephemeral_for=member["id"])
        return 200, reply

    def followup(self, interaction_id):
        record = STATE.interactions.get(interaction_id)
        if record is None:
            raise Problem(404, "Unknown Interaction", 10062)
        content, embeds, components = discord_message(self.body_value("message"))
        attachments = self.message_image(self.body_value("message"))
        with STATE.lock:
            if self.body_value("visibility") == "channel":
                STATE.add_message(record["channel"], content, embeds, attachments, components)
                return 204, None
            target = None
            if self.body_value("replaces") and record["source"]:
                target = STATE.find_message(record["source"])
                if record["placeholder"]:
                    self.drop(record["placeholder"])
                    record["placeholder"] = None
            elif record["placeholder"]:
                target = STATE.find_message(record["placeholder"])
                record["placeholder"] = None
            if target is None:
                STATE.add_message(record["channel"], content, embeds, attachments, components,
                                  ephemeral_for=record["user"])
            else:
                target.update({"content": content, "embeds": embeds, "attachments": attachments,
                               "components": components})
        return 204, None

    def drop_placeholder(self, record):
        if record["placeholder"]:
            self.drop(record["placeholder"])
            record["placeholder"] = None

    @staticmethod
    def drop(message_id):
        for messages in STATE.messages.values():
            messages[:] = [m for m in messages if m["id"] != message_id]

    def view_member(self):
        member = STATE.member(self.body_value("as"))
        if member is None:
            raise Problem(404, "Unknown Member", 10007)
        return member



API = r"/api(?:/v\d+)?"
ROUTES = [(verb, re.compile(pattern), route) for verb, pattern, route in [
    ("GET", API + r"/users/@me", Handler.me),
    ("GET", API + r"/guilds/(\d+)", Handler.guild),
    ("GET", API + r"/guilds/(\d+)/roles", Handler.roles),
    ("GET", API + r"/guilds/(\d+)/emojis", Handler.emojis),
    ("GET", API + r"/guilds/(\d+)/channels", Handler.channels),
    ("POST", API + r"/guilds/(\d+)/channels", Handler.create_channel),
    ("GET", API + r"/guilds/(\d+)/members/(\d+)", Handler.member),
    ("GET", API + r"/guilds/(\d+)/members", Handler.members),
    ("PUT", API + r"/guilds/(\d+)/members/(\d+)/roles/(\d+)", Handler.add_member_role),
    ("DELETE", API + r"/guilds/(\d+)/members/(\d+)/roles/(\d+)", Handler.remove_member_role),
    ("GET", API + r"/guilds/(\d+)/threads/active", Handler.active_threads),
    ("GET", API + r"/channels/(\d+)", Handler.get_channel),
    ("PATCH", API + r"/channels/(\d+)", Handler.patch_channel),
    ("PUT", API + r"/channels/(\d+)/permissions/(\d+)", Handler.put_permission),
    ("GET", API + r"/channels/(\d+)/messages", Handler.list_messages),
    ("POST", API + r"/channels/(\d+)/messages", Handler.post_message),
    ("GET", API + r"/channels/(\d+)/messages/(\d+)", Handler.get_message),
    ("PATCH", API + r"/channels/(\d+)/messages/(\d+)", Handler.patch_message),
    ("POST", API + r"/channels/(\d+)/messages/(\d+)/threads", Handler.thread_from_message),
    ("POST", API + r"/channels/(\d+)/threads", Handler.create_thread),
    ("GET", API + r"/channels/(\d+)/threads/archived/public", Handler.archived_threads),
    ("GET", API + r"/channels/(\d+)/webhooks", Handler.list_webhooks),
    ("POST", API + r"/channels/(\d+)/webhooks", Handler.create_webhook),
    ("POST", r"/api(/v\d+)?/webhooks/(\d+)/([A-Za-z0-9_-]+)", Handler.execute_webhook),
    ("GET", r"/api(/v\d+)?/webhooks/(\d+)/([A-Za-z0-9_-]+)/messages/(\d+)", Handler.get_webhook_message),
    ("PATCH", r"/api(/v\d+)?/webhooks/(\d+)/([A-Za-z0-9_-]+)/messages/(\d+)", Handler.patch_webhook_message),
    ("POST", API + r"/applications/(\d+)/guilds/(\d+)/commands", Handler.register_command),
    ("PUT", API + r"/applications/(\d+)/guilds/(\d+)/commands", Handler.register_command),
    ("GET", r"/attachments/(\d+)/([^/]+)", Handler.attachment),
    ("GET", r"/sim/log", Handler.sim_log),
    ("POST", r"/sim/reset", Handler.sim_reset),
    ("GET", r"/sim/guild", Handler.sim_guild),
    ("POST", r"/sim/clock", Handler.sim_clock),
    ("POST", r"/sim/view/message", Handler.view_message),
    ("POST", r"/sim/interactions/(\d+)/followups", Handler.followup),
    ("GET", r"/view", Handler.view_page),
    ("GET", r"/guide", Handler.guide_page),
    ("GET", r"/view/([a-z.-]+)", Handler.view_static),
    ("GET", r"/sim/view/state", Handler.view_state),
    ("POST", r"/sim/view/interact", Handler.view_interact),
    ("POST", r"/sim/view/webhook", Handler.view_webhook),
]]


def start(host, port, ctc_url):
    CTC_URL["value"] = ctc_url.rstrip("/")
    httpd = ThreadingHTTPServer((host, port), Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8790)
    parser.add_argument("--ctc-url", default="http://ctc:8080")
    parser.add_argument("--public-url", default="http://discord-standin:8790")
    arguments = parser.parse_args()
    CTC_URL["value"] = arguments.ctc_url.rstrip("/")
    PUBLIC_URL["value"] = arguments.public_url.rstrip("/")
    ThreadingHTTPServer((arguments.host, arguments.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
