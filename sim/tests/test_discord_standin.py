import datetime
import json
import pathlib
import sys
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from discord_standin import server  # noqa: E402
from discord_standin.state import State  # noqa: E402

VIEW_CHANNEL = 1 << 10


class FakeCtc(BaseHTTPRequestHandler):
    received = []

    clock_status = 200

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/sim/clock":
            answer = json.dumps(body if FakeCtc.clock_status == 200 else {"error": "never goes back"}).encode()
            self.send_response(FakeCtc.clock_status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(answer)))
            self.end_headers()
            self.wfile.write(answer)
            return
        FakeCtc.received.append(body)
        if body["action"] == "fast":
            followup = json.dumps({"visibility": "private", "replaces": False, "message": {
                "content": "You cannot use this here.", "buttons": [], "selection": None, "embed": None}}).encode()
            urllib.request.urlopen(urllib.request.Request(
                FakeCtc.standin + "/sim/interactions/%s/followups" % body["id"], data=followup, method="POST",
                headers={"Content-Type": "application/json"})).close()
            answer = json.dumps({"type": "deferred"}).encode()
        elif body["action"] == "silent":
            answer = json.dumps({"type": "failed"}).encode()
        elif body["action"] == "stats":
            answer = json.dumps({"type": "deferred"}).encode()
        else:
            answer = json.dumps({"type": "private", "message": {"content": "only for you", "buttons": [],
                                                                "selection": None, "embed": None}}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(answer)))
        self.end_headers()
        self.wfile.write(answer)

    def log_message(self, *args):
        pass


class StandinTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.ctc = ThreadingHTTPServer(("127.0.0.1", 0), FakeCtc)
        threading.Thread(target=cls.ctc.serve_forever, daemon=True).start()
        cls.standin = server.start("127.0.0.1", 0, "http://127.0.0.1:%d" % cls.ctc.server_port)
        cls.base = "http://127.0.0.1:%d" % cls.standin.server_port
        FakeCtc.standin = cls.base
        cls.guild = server.STATE.guild["id"]

    @classmethod
    def tearDownClass(cls):
        for httpd in (cls.standin, cls.ctc):
            httpd.shutdown()
            httpd.server_close()

    def setUp(self):
        self.call("POST", "/sim/reset")
        FakeCtc.received.clear()
        FakeCtc.clock_status = 200

    def call(self, method, path, body=None, headers=None, raw=None):
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        request = urllib.request.Request(self.base + path, data=data, method=method, headers=headers or {})
        if body is not None:
            request.add_header("Content-Type", "application/json")
        with urllib.request.urlopen(request) as response:
            payload = response.read()
            kind = response.headers.get("Content-Type", "")
            return json.loads(payload) if payload and "json" in kind else payload

    def failure(self, method, path, raw=None, content_type="application/json"):
        request = urllib.request.Request(self.base + path, data=raw, method=method, headers={"Content-Type": content_type})
        with self.assertRaises(urllib.error.HTTPError) as caught:
            urllib.request.urlopen(request)
        return caught.exception.code, json.loads(caught.exception.read())

    def member(self, name):
        return next(m["id"] for m in server.STATE.guild["members"] if m["username"] == name)

    def test_given_no_clock_call_when_a_message_is_posted_then_it_carries_the_real_time(self):
        # when
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "announcements")
        message = self.call("POST", "/api/v10/channels/%s/messages" % channel, {"content": "Hello"})

        # then
        age = datetime.datetime.now(datetime.timezone.utc) - datetime.datetime.fromisoformat(message["timestamp"])
        self.assertLess(abs(age.total_seconds()), 5)

    def test_given_clock_call_when_ctc_accepts_then_messages_and_state_carry_the_new_time(self):
        # when
        self.call("POST", "/sim/clock", {"instant": "2027-03-20T21:00:00Z"})
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "announcements")
        message = self.call("POST", "/api/v10/channels/%s/messages" % channel, {"content": "Hello"})

        # then
        self.assertTrue(message["timestamp"].startswith("2027-03-20T21:00:0"), message["timestamp"])
        state = self.call("GET", "/sim/view/state?now=1&as=" + self.member("alpha-manager"))
        self.assertTrue(state["now"].startswith("2027-03-20T21:00:0"), state["now"])

    def test_given_clock_call_when_ctc_refuses_then_the_refusal_is_passed_on_and_the_time_stays(self):
        # given
        self.call("POST", "/sim/clock", {"instant": "2027-03-20T21:00:00Z"})
        FakeCtc.clock_status = 409

        # when
        status, body = self.failure("POST", "/sim/clock", b'{"instant": "2027-03-19T21:00:00Z"}')

        # then
        self.assertEqual(409, status)
        self.assertIn("never goes back", body["message"])
        self.assertEqual(20, server.STATE.now().day)

    def test_given_unreadable_instant_when_setting_the_clock_then_ctc_is_not_asked(self):
        for raw in (b'{"instant": "tomorrow"}', b'{}', b'{"instant": "2027-03-20T21:00:00"}'):
            self.assertEqual(400, self.failure("POST", "/sim/clock", raw)[0], raw)

    def test_given_chat_message_when_a_member_writes_then_everybody_in_the_channel_sees_the_author(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "team-alpha")
        manager, stranger = self.member("alpha-manager"), self.member("bravo-manager")

        # when
        self.call("POST", "/sim/view/message", {"as": manager, "channelId": channel, "content": "Picks are in."})

        # then
        state = self.call("GET", "/sim/view/state?as=" + self.member("alpha-driver-1"))
        self.assertEqual([("alpha-manager", "Picks are in.", False)],
                         [(m["author"]["username"], m["content"], m["author"].get("bot", False)) for m in state["messages"][channel]])
        self.assertEqual(403, self.failure("POST", "/sim/view/message", json.dumps(
            {"as": stranger, "channelId": channel, "content": "Hello"}).encode())[0])
        self.assertEqual(400, self.failure("POST", "/sim/view/message", json.dumps(
            {"as": manager, "channelId": channel, "content": " "}).encode())[0])

    def test_given_view_state_when_reading_then_members_are_listed_without_their_roles(self):
        state = self.call("GET", "/sim/view/state?as=" + self.member("alpha-manager"))
        listed = next(m for m in state["members"] if m["username"] == "CTC Manager")
        self.assertEqual({"id", "username", "bot", "color"}, set(listed))
        self.assertTrue(listed["bot"])

    def test_given_guild_name_when_loading_then_only_a_file_beside_the_state_is_taken(self):
        self.assertEqual("CTC Simulation", State().guild["name"])
        self.assertEqual("Community Team Cup", State("guild-guides.json").guild["name"])
        for name in ("../guild.json", "/etc/passwd", "view/guild.json", "", "missing.json"):
            with self.assertRaises(ValueError, msg=name):
                State(name)

    def test_given_guild_of_the_guides_when_viewing_then_private_channels_belong_to_their_team(self):
        # given
        state = State("guild-guides.json")
        seen = {m["username"]: {c["name"] for c in state.visible_state(m["id"])["channels"]} for m in state.guild["members"]}

        # then
        public = {"announcements", "match-day-info", "results", "leaderboards"}
        self.assertEqual("CTC Manager App", state.bot()["username"])
        for name in ("NGR Marlow", "SLM Okafor"):
            self.assertLessEqual(public, seen[name])
            self.assertNotIn("stewards", seen[name])
        self.assertIn("northgate-racing", seen["NGR Marlow"])
        self.assertNotIn("silverline-motorsport", seen["NGR Marlow"])
        self.assertIn("silverline-motorsport", seen["SLM Okafor"])
        self.assertIn("stewards", seen["Steward Bergmann"])
        self.assertNotIn("northgate-racing", seen["Steward Bergmann"])

    def test_given_guild_of_the_guides_when_reading_roles_then_one_member_is_a_team_manager(self):
        # given
        guild = State("guild-guides.json").guild
        role = next(r["id"] for r in guild["roles"] if r["name"] == "Team Manager")

        # then
        self.assertEqual(["NGR Marlow"], [m["username"] for m in guild["members"] if role in m["roles"]])
        self.assertNotIn("Team Manager", [r["name"] for r in State("guild.json").guild["roles"]])

    def test_given_an_option_with_a_description_when_ctc_answers_then_the_menu_keeps_it(self):
        # when
        _, _, components = server.discord_message({"content": "Test", "selection": {"id": "s", "options": [
            {"label": "One", "value": "1", "description": "No longer active"}, {"label": "Two", "value": "2"}]}})

        # then
        self.assertEqual(["No longer active", None], [o["description"] for o in components[0]["components"][0]["options"]])

    def test_given_private_channel_when_viewing_as_non_member_then_channel_is_hidden(self):
        # given
        alpha_role = next(r["id"] for r in server.STATE.guild["roles"] if r["name"] == "Test-Alpha")
        created = self.call("POST", "/api/v10/guilds/%s/channels" % self.guild, {
            "name": "md1-alpha-vs-bravo", "type": 0,
            "permission_overwrites": [{"id": self.guild, "type": 0, "allow": "0", "deny": str(VIEW_CHANNEL)},
                                      {"id": alpha_role, "type": 0, "allow": str(VIEW_CHANNEL), "deny": "0"}]})

        # when
        bravo = self.call("GET", "/sim/view/state?as=" + self.member("bravo-driver-1"))
        alpha = self.call("GET", "/sim/view/state?as=" + self.member("alpha-driver-1"))

        # then
        self.assertNotIn(created["id"], [c["id"] for c in bravo["channels"]], "denied @everyone hides the channel")
        self.assertIn(created["id"], [c["id"] for c in alpha["channels"]], "the team role sees its match channel")

    def test_given_webhook_post_with_attachment_when_reading_then_message_and_file_are_served(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "announcements")
        hook = self.call("POST", "/api/v10/channels/%s/webhooks" % channel, {"name": "CTC"})
        boundary = uuid.uuid4().hex
        png = b"\x89PNG\r\n\x1a\nfake"
        raw = ("--%s\r\nContent-Disposition: form-data; name=\"payload_json\"\r\nContent-Type: application/json\r\n\r\n"
               "{\"content\": \"Matchday 1 settings\"}\r\n--%s\r\nContent-Disposition: form-data; name=\"files[0]\";"
               " filename=\"settings.png\"\r\nContent-Type: image/png\r\n\r\n" % (boundary, boundary)).encode() + png \
            + ("\r\n--%s--\r\n" % boundary).encode()

        # when
        message = self.call("POST", "/api/webhooks/%s/%s?wait=true" % (hook["id"], hook["token"]), raw=raw,
                            headers={"Content-Type": "multipart/form-data; boundary=" + boundary})

        # then
        self.assertEqual("Matchday 1 settings", message["content"])
        url = message["attachments"][0]["url"]
        self.assertEqual(png, self.call("GET", url[url.index("/attachments/"):]))
        state = self.call("GET", "/sim/view/state?as=" + self.member("alpha-driver-1"))
        self.assertEqual(["Matchday 1 settings"], [m["content"] for m in state["messages"][channel]])

    def test_given_webhooks_when_listing_a_channel_then_only_its_own_with_their_creator(self):
        channels = [self.call("POST", "/api/v10/guilds/%s/channels" % self.guild, {"name": name, "type": 0})["id"]
                    for name in ("hooks", "other-hooks")]
        path = "/api/v10/channels/%s/webhooks"
        created = [self.call("POST", path % channel, {"name": "CTC Manager"}) for channel in channels]
        self.assertEqual([created[0]], self.call("GET", path % channels[0]))
        self.assertEqual(self.call("GET", "/api/v10/users/@me")["id"], created[0]["user"]["id"])

    def test_given_command_from_view_when_ctc_answers_privately_then_only_the_actor_sees_it(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "team-alpha")
        actor = self.member("alpha-manager")

        # when
        self.call("POST", "/sim/view/interact", {"as": actor, "channelId": channel, "kind": "COMMAND",
                                                 "action": "picks", "values": {}})

        # then
        self.assertEqual(actor, FakeCtc.received[0]["userId"])
        self.assertEqual(self.guild, FakeCtc.received[0]["guildId"])
        mine = self.call("GET", "/sim/view/state?as=" + actor)["messages"][channel]
        other = self.call("GET", "/sim/view/state?as=" + self.member("alpha-driver-1"))["messages"][channel]
        self.assertEqual(["only for you"], [m["content"] for m in mine])
        self.assertEqual([], other, "an ephemeral reply stays with its actor")

    def test_given_follow_up_before_the_first_reply_when_viewing_then_the_refusal_is_shown_once(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "team-alpha")
        actor = self.member("alpha-driver-3")

        # when
        self.call("POST", "/sim/view/interact", {"as": actor, "channelId": channel, "kind": "BUTTON",
                                                 "action": "fast", "values": {}})

        # then
        mine = self.call("GET", "/sim/view/state?as=" + actor)["messages"][channel]
        self.assertEqual(["You cannot use this here."], [m["content"] for m in mine],
                         "an early follow-up is kept and no thinking message stays behind")

    def test_given_calls_when_reading_log_then_every_call_is_listed_in_order(self):
        # given
        self.call("GET", "/api/v10/users/@me")
        self.call("GET", "/api/v10/guilds/%s/roles" % self.guild)

        # when
        log = self.call("GET", "/sim/log")

        # then
        self.assertEqual(["GET /api/v10/users/@me", "GET /api/v10/guilds/%s/roles" % self.guild],
                         ["%s %s" % (entry["method"], entry["path"]) for entry in log])

    def test_given_nothing_happens_when_viewing_twice_then_both_states_are_equal(self):
        path = "/sim/view/state?as=" + self.member("alpha-manager")
        first = self.call("GET", path)
        time.sleep(0.01)
        self.assertEqual(first, self.call("GET", path), "the page of the matchday film redraws on every difference")

    def test_given_member_list_when_paging_then_everybody_comes_once_in_order(self):
        # when
        path = "/api/v10/guilds/%s/members?limit=2&after=" % self.guild
        seen, after = [], "0"
        while page := self.call("GET", path + after):
            self.assertLessEqual(len(page), 2)
            seen += [(m["user"]["id"], m["roles"]) for m in page]
            after = page[-1]["user"]["id"]

        # then
        expected = sorted(((m["id"], m["roles"]) for m in server.STATE.guild["members"]), key=lambda m: int(m[0]))
        self.assertEqual(expected, seen)

    def test_given_member_when_changing_a_role_then_it_shows_and_repeats_without_harm(self):
        # given
        member = self.member("alpha-manager")
        role = next(r["id"] for r in server.STATE.guild["roles"] if r["name"] == "Test-Bravo")
        path = "/api/v10/guilds/%s/members/%s" % (self.guild, member)
        before = self.call("GET", path)["roles"]

        # when
        self.call("PUT", path + "/roles/" + role)
        self.call("PUT", path + "/roles/" + role)
        given = self.call("GET", path)["roles"]
        self.call("DELETE", path + "/roles/" + role)
        self.call("DELETE", path + "/roles/" + role)

        # then
        self.assertEqual(before + [role], given)
        self.assertEqual(before, self.call("GET", path)["roles"])

    def test_given_unknown_member_or_role_when_changing_a_role_then_discord_codes(self):
        # given
        member = self.member("alpha-manager")
        role = server.STATE.guild["roles"][-1]["id"]

        # when / then
        for method in ("PUT", "DELETE"):
            status, body = self.failure(method, "/api/v10/guilds/%s/members/1/roles/%s" % (self.guild, role))
            self.assertEqual((404, 10007), (status, body["code"]))
            status, body = self.failure(method, "/api/v10/guilds/%s/members/%s/roles/1" % (self.guild, member))
            self.assertEqual((404, 10011), (status, body["code"]))

    def test_given_unknown_member_when_fetching_then_discord_404(self):
        # when / then
        with self.assertRaises(urllib.error.HTTPError) as failure:
            self.call("GET", "/api/v10/guilds/%s/members/1" % self.guild)
        self.assertEqual(404, failure.exception.code)
        failure.exception.close()

    def test_given_deferred_command_when_ctc_follows_up_then_the_thinking_message_is_replaced(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "announcements")
        actor = self.member("bravo-driver-2")
        self.call("POST", "/api/v10/applications/%s/guilds/%s/commands" % (server.STATE.guild["application_id"], self.guild),
                  {"type": 1, "name": "stats", "description": "Statistics"})
        self.call("POST", "/sim/view/interact", {"as": actor, "channelId": channel, "kind": "COMMAND",
                                                 "text": "/stats driver name:\"Bravo Two\""})
        interaction = FakeCtc.received[0]

        # when
        self.call("POST", "/sim/interactions/%s/followups" % interaction["id"], {
            "visibility": "private", "replaces": False,
            "message": {"content": "", "buttons": [], "selection": None,
                        "embed": {"title": "Bravo Two", "description": "3 races", "fields": [], "footer": None}}})

        # then
        self.assertEqual(("stats", "driver", {"name": ["Bravo Two"]}),
                         (interaction["action"], interaction["subcommand"], interaction["values"]))
        mine = self.call("GET", "/sim/view/state?as=" + actor)["messages"][channel]
        self.assertEqual([["Bravo Two"]], [[e["title"] for e in m["embeds"]] for m in mine],
                         "the follow-up replaces the thinking message")

    def test_given_follow_up_with_image_when_delivered_then_the_message_shows_it(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "announcements")
        actor = self.member("bravo-driver-2")
        self.call("POST", "/sim/view/interact", {"as": actor, "channelId": channel, "kind": "BUTTON",
                                                 "action": "stats", "values": {}})
        followups = "/sim/interactions/%s/followups" % FakeCtc.received[0]["id"]
        message = {"content": "", "buttons": [], "selection": None, "image": {"name": "driver-card.png", "bytes": "iVBORw0K"},
                   "embed": {"title": "Bravo Two", "description": None, "fields": [], "footer": None}}

        # when
        self.call("POST", followups, {"visibility": "private", "replaces": False, "message": message})
        self.call("POST", followups, {"visibility": "channel", "replaces": False, "message": message})

        # then
        shown = self.call("GET", "/sim/view/state?as=" + actor)["messages"][channel]
        self.assertEqual([["driver-card.png"], ["driver-card.png"]],
                         [[a["filename"] for a in m["attachments"]] for m in shown], "private and visible answer carry it")
        attachment = shown[0]["attachments"][0]
        self.assertEqual("image/png", attachment["content_type"])
        self.assertEqual(b"\x89PNG\r\n", self.call("GET", urllib.parse.urlparse(attachment["url"]).path))

    def test_given_buttons_in_two_rows_when_ctc_answers_then_the_message_keeps_the_rows(self):
        # when
        _, _, components = server.discord_message({"content": "Test", "buttons": [
            {"id": "send", "label": "Send", "row": 1}, {"id": "add", "label": "Add", "row": 0}, {"id": "old", "label": "Old"}]})

        # then
        self.assertEqual([["add", "old"], ["send"]], [[b["custom_id"] for b in row["components"]] for row in components])

    def test_given_unacknowledged_interaction_when_viewing_then_it_shows_that_the_interaction_failed(self):
        # given
        channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "team-alpha")
        actor = self.member("alpha-driver-3")

        # when
        self.call("POST", "/sim/view/interact", {"as": actor, "channelId": channel, "kind": "BUTTON",
                                                 "action": "silent", "values": {}})

        # then
        mine = self.call("GET", "/sim/view/state?as=" + actor)["messages"][channel]
        self.assertEqual(["This interaction failed"], [m["content"] for m in mine],
                         "no thinking message stays behind an interaction CTC never acknowledged")

    def test_given_text_limit_when_listing_messages_then_discord_shaped_400(self):
        # when
        status, body = self.failure("GET", "/api/v10/channels/900000000000000201/messages?limit=abc")

        # then
        self.assertEqual((400, 50035), (status, body["code"]), "a bad query answers like Discord, not with a reset")

    def test_given_invalid_json_when_posting_then_discord_shaped_400(self):
        # when
        status, body = self.failure("POST", "/api/v10/channels/900000000000000201/messages", raw=b"{nope")

        # then
        self.assertEqual((400, 50109), (status, body["code"]))

    def test_given_body_of_unexpected_shape_when_posting_then_json_500(self):
        # when
        status, body = self.failure("POST", "/api/v10/guilds/%s/channels" % self.guild,
                                    raw=json.dumps({"name": "x", "permission_overwrites": [1]}).encode())

        # then
        self.assertEqual(500, status, "an unexpected error still answers the request")
        self.assertIn("message", body)

    def test_given_more_than_one_page_when_paging_with_before_then_every_message_once(self):
        # given
        channel = "900000000000000201"
        for number in range(120):
            self.call("POST", "/api/v10/channels/%s/messages" % channel, {"content": "m%d" % number})

        # when
        first = self.call("GET", "/api/v10/channels/%s/messages?limit=100" % channel)
        second = self.call("GET", "/api/v10/channels/%s/messages?limit=100&before=%s" % (channel, first[-1]["id"]))

        # then
        ids = [m["id"] for m in first + second]
        self.assertEqual(120, len(set(ids)), "paging returns every message exactly once")
        self.assertEqual("m119", first[0]["content"], "newest first, like Discord")

    def test_given_archived_threads_when_paging_then_unique_timestamps_and_has_more(self):
        # given
        parent = "900000000000000205"
        for number in range(3):
            thread = self.call("POST", "/api/v10/channels/%s/threads" % parent, {"name": "t%d" % number, "type": 11})
            self.call("PATCH", "/api/v10/channels/%s" % thread["id"], {"archived": True})

        # when
        page = self.call("GET", "/api/v10/channels/%s/threads/archived/public?limit=2" % parent)
        cursor = page["threads"][-1]["thread_metadata"]["archive_timestamp"]
        rest = self.call("GET", "/api/v10/channels/%s/threads/archived/public?limit=2&before=%s" % (parent, cursor))

        # then
        self.assertTrue(page["has_more"])
        self.assertFalse(rest["has_more"])
        self.assertEqual(["t2", "t1", "t0"], [t["name"] for t in page["threads"] + rest["threads"]],
                         "newest archive first, continued by the before cursor")

    def test_given_category_with_overwrites_when_creating_a_channel_without_any_then_it_copies_them(self):
        # given
        deny_everyone = [{"id": self.guild, "type": 0, "allow": "0", "deny": str(VIEW_CHANNEL)}]
        category = self.call("POST", "/api/v10/guilds/%s/channels" % self.guild,
                             {"name": "Hidden", "type": 4, "permission_overwrites": deny_everyone})

        # when
        child = self.call("POST", "/api/v10/guilds/%s/channels" % self.guild,
                          {"name": "inside", "type": 0, "parent_id": category["id"]})
        server.STATE.channel(category["id"])["permission_overwrites"] = []

        # then
        driver = server.STATE.member(self.member("alpha-driver-1"))
        self.assertFalse(server.STATE.can_view(driver, server.STATE.channel(child["id"])),
                         "the copy made at creation decides, not the category's later overwrites")

    def test_given_guild_owner_without_roles_when_viewing_private_channel_then_visible(self):
        # given
        owner = server.STATE.member(server.STATE.guild["owner_id"])
        owner["roles"] = []
        stewards = next(c for c in server.STATE.guild["channels"] if c["name"] == "stewards")

        # when / then
        self.assertTrue(server.STATE.can_view(owner, stewards), "the guild owner sees every channel")

    def test_given_whole_second_cursor_when_paging_archived_threads_then_the_cursor_thread_is_excluded(self):
        # given
        parent = "900000000000000205"
        thread = self.call("POST", "/api/v10/channels/%s/threads" % parent, {"name": "edge", "type": 11})
        self.call("PATCH", "/api/v10/channels/%s" % thread["id"], {"archived": True})
        server.STATE.channel(thread["id"])["thread_metadata"]["archive_timestamp"] = "2026-01-01T00:00:01.000Z"

        # when
        page = self.call("GET", "/api/v10/channels/%s/threads/archived/public?before=2026-01-01T00:00:01Z" % parent)

        # then
        self.assertEqual([], page["threads"], "the cursor compares as an instant, as Java's Instant.toString() writes it")

    def test_given_unarchived_thread_when_archived_again_then_its_archive_timestamp_moves(self):
        # given
        thread = self.call("POST", "/api/v10/channels/900000000000000205/threads", {"name": "again", "type": 11})
        self.call("PATCH", "/api/v10/channels/%s" % thread["id"], {"archived": True})
        first = server.STATE.channel(thread["id"])["thread_metadata"]["archive_timestamp"]

        # when
        unarchived = self.call("PATCH", "/api/v10/channels/%s" % thread["id"], {"archived": False})

        # then
        self.assertGreater(unarchived["thread_metadata"]["archive_timestamp"], first,
                           "Discord sets the timestamp on every archive status change")

    def test_given_channel_answer_when_the_guild_changes_afterwards_then_the_answer_is_a_copy(self):
        # given
        channel_id = "900000000000000201"

        # when
        snapshot = server.STATE.channel_copy(channel_id)
        server.STATE.channel(channel_id)["topic"] = "changed"

        # then
        self.assertNotEqual("changed", snapshot.get("topic"), "answers are serialized from a copy taken under the lock")


if __name__ == "__main__":
    unittest.main()
