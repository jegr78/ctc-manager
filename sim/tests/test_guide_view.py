import datetime
import json
import pathlib
import sys
import unittest
import unittest.mock
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from discord_standin import server  # noqa: E402
from guides.stage import Stage  # noqa: E402
from discord_standin.state import State  # noqa: E402

try:
    from playwright.sync_api import sync_playwright
except ImportError:
    sync_playwright = None

BUTTONS = {"type": 1, "components": [{"type": 2, "custom_id": "go", "label": "Enter lineup"}]}


def select(low, high):
    return {"type": 1, "components": [{"type": 3, "custom_id": "pick", "placeholder": "Select drivers", "min_values": low, "max_values": high,
                                       "options": [{"label": "Driver %d" % n, "value": "d%d" % n, "default": n == 1 and high > 1}
                                                   for n in range(1, 5)]}]}


@unittest.skipIf(sync_playwright is None, "the guide view test needs Python Playwright")
class GuideViewTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.previous = server.STATE
        server.STATE = State("guild-guides.json")
        cls.standin = server.start("127.0.0.1", 0, "http://127.0.0.1:9")
        cls.base = "http://127.0.0.1:%d" % cls.standin.server_port
        cls.playwright = sync_playwright().start()
        cls.browser = cls.playwright.chromium.launch()

    @classmethod
    def tearDownClass(cls):
        cls.browser.close()
        cls.playwright.stop()
        cls.standin.shutdown()
        cls.standin.server_close()
        server.STATE = cls.previous

    def setUp(self):
        server.STATE.reset()
        server.STATE.commands.append({"name": "lineup", "description": "Submit your lineup"})
        server.STATE.commands.append({"name": "picks", "description": "Submit your picks"})
        self.channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "northgate-racing")
        self.member = next(m["id"] for m in server.STATE.guild["members"] if m["username"] == "NGR Marlow")
        self.sent = []

    def open(self):
        context = self.browser.new_context(viewport={"width": 1280, "height": 620}, locale="en-GB", timezone_id="Europe/London")
        self.addCleanup(context.close)
        page = context.new_page()
        self.errors = []
        page.on("pageerror", lambda error: self.errors.append(str(error)))
        self.reply = {"type": "deferred"}

        def interact(route):
            self.sent.append(json.loads(route.request.post_data))
            route.fulfill(status=200, content_type="application/json", body=json.dumps(self.reply))
        page.route("**/sim/view/interact", interact)
        page.goto("%s/guide?as=%s&channel=%s" % (self.base, self.member, self.channel))
        page.wait_for_function("window.guideReady === true")
        return page

    def bot(self, content="", components=(), private=True):
        return server.STATE.add_message(self.channel, content, components=list(components), ephemeral_for=self.member if private else None)

    def test_given_a_slash_when_typing_then_the_commands_are_listed_and_enter_sends_one(self):
        page = self.open()
        page.get_by_test_id("command-input").press_sequentially("/li")
        option = page.get_by_test_id("command-option-lineup")
        self.assertIn("Submit your lineup", option.inner_text())
        self.assertIn("CTC Manager App", option.inner_text())
        self.assertEqual(0, page.get_by_test_id("command-option-picks").count())
        page.get_by_test_id("command-input").press("Enter")
        page.wait_for_timeout(100)
        self.assertEqual([("COMMAND", "/lineup", self.channel)], [(s["kind"], s["text"], s["channelId"]) for s in self.sent])
        self.assertEqual("", page.get_by_test_id("command-input").input_value())

    def test_given_a_button_when_clicking_then_its_action_and_message_are_sent(self):
        message = self.bot("Choose", [BUTTONS])
        page = self.open()
        page.get_by_role("button", name="Enter lineup").click()
        page.wait_for_timeout(100)
        self.assertEqual(("BUTTON", "go", message["id"]), (self.sent[0]["kind"], self.sent[0]["action"], self.sent[0]["sourceMessageId"]))

    def test_given_a_single_select_when_choosing_then_it_is_sent_at_once(self):
        self.bot("Choose", [select(1, 1)])
        page = self.open()
        self.assertEqual(0, page.get_by_test_id("option-d2").count())
        page.get_by_test_id("select-pick").click()
        page.get_by_test_id("option-d2").click()
        page.wait_for_timeout(100)
        self.assertEqual([{"selection": ["d2"]}], [s["values"] for s in self.sent])

    def test_given_a_multi_select_when_choosing_several_then_they_are_sent_once_on_closing(self):
        self.bot("Choose", [select(1, 4)])
        page = self.open()
        page.get_by_test_id("select-pick").click()
        self.assertEqual("true", page.get_by_test_id("option-d1").get_attribute("aria-selected"))
        page.get_by_test_id("option-d3").click()
        page.get_by_test_id("option-d1").click()
        page.get_by_test_id("option-d4").click()
        self.assertEqual([], self.sent)
        page.get_by_test_id("channel-title").click()
        page.wait_for_timeout(100)
        self.assertEqual([{"selection": ["d3", "d4"]}], [s["values"] for s in self.sent])

    def test_given_a_modal_when_submitting_then_text_and_choices_are_sent(self):
        self.bot("Choose", [BUTTONS])
        page = self.open()
        self.reply = {"type": "modal", "id": "form", "title": "Picks: race values", "fields": [
            {"type": "text", "id": "laps", "label": "Number of laps", "required": True, "maxLength": 10, "value": ""},
            {"type": "select", "id": "tyres", "label": "Available dry tyres", "minValues": 1, "maxValues": 3,
             "options": [{"label": "Racing Hard", "value": "RH"}, {"label": "Racing Medium", "value": "RM", "defaultSelected": True}]}]}
        page.get_by_role("button", name="Enter lineup").click()
        page.get_by_test_id("modal").wait_for(state="visible")
        self.assertEqual("Picks: race values", page.get_by_test_id("modal-title").inner_text())
        page.get_by_label("Number of laps").fill("24")
        self.reply = {"type": "deferred"}
        page.get_by_test_id("select-tyres").click()
        page.get_by_test_id("option-RH").click()
        page.get_by_test_id("modal-title").click()
        page.get_by_test_id("modal-submit").click()
        page.wait_for_timeout(100)
        self.assertEqual(("MODAL", "form", {"laps": ["24"], "tyres": ["RH", "RM"]}),
                         (self.sent[1]["kind"], self.sent[1]["action"], self.sent[1]["values"]))
        self.assertFalse(page.get_by_test_id("modal").is_visible())

    def test_given_markup_when_rendering_then_it_reads_as_in_discord_and_html_stays_text(self):
        server.STATE.set_now(datetime.datetime.fromisoformat("2027-03-18T19:00:00+00:00"))
        self.bot("**Deadline** <t:1805565600:F> · <t:1805565600:R> by <@%s> <b>x</b>\n-# small" % self.member)
        page = self.open()
        text = page.get_by_test_id("message").inner_text()
        self.assertIn("Deadline Saturday, 20 March 2027 at 18:00 · in 2 days by @NGR Marlow <b>x</b>", text)
        self.assertEqual("Deadline", page.locator("[data-testid=message] strong").first.inner_text())
        self.assertEqual("small", page.locator("[data-testid=message] small").inner_text())

    def test_given_a_list_line_when_rendering_then_it_has_a_bullet(self):
        self.bot("+ add One\n- remove Two")
        self.assertIn("+ add One\n• remove Two", self.open().get_by_test_id("message").inner_text())

    def test_given_an_option_with_a_description_when_opening_the_menu_then_both_are_shown(self):
        self.bot("Test", [{"type": 1, "components": [{"type": 3, "custom_id": "s", "placeholder": "Choose a driver", "options": [
            {"label": "One", "value": "1", "description": "No longer active"}]}]}])
        page = self.open()
        page.get_by_label("Choose a driver").click()
        self.assertEqual("One\nNo longer active", page.get_by_role("option").inner_text())

    def test_given_a_thread_from_a_message_when_opening_it_then_that_message_stands_first(self):
        starter = self.bot("The report", private=False)
        thread = {"id": starter["id"], "guild_id": server.STATE.guild["id"], "type": 11, "name": "Case 1", "parent_id": self.channel,
                  "permission_overwrites": [], "thread_metadata": {"archived": False, "locked": False}}
        server.STATE.guild["channels"].append(thread)
        starter["thread"] = thread
        server.STATE.add_message(thread["id"], "An answer")
        page = self.open()
        page.get_by_test_id("channel-Case 1").click()
        page.wait_for_function("document.querySelectorAll('[data-testid=message]').length === 2", timeout=3000)
        texts = page.get_by_test_id("message").all_inner_texts()
        self.assertIn("The report", texts[0])
        self.assertNotIn("Case 1", texts[0], "the link to the thread is not repeated inside it")
        self.assertIn("An answer", texts[1])

    def test_given_two_new_messages_when_waiting_then_the_answer_counts_even_if_it_is_not_the_last(self):
        self.bot("Saved long ago")
        stage = Stage(self.browser, self.base)
        self.addCleanup(lambda: [page.context.close() for page in stage.pages.values()])
        stage.show("NGR Marlow", "northgate-racing")
        before = stage.text("NGR Marlow")
        self.bot("Saved revision 1")
        self.bot("A notice for everybody", private=False)
        stage.show("NGR Marlow", "northgate-racing")
        self.assertTrue(stage.wait("NGR Marlow", "Saved revision 1", before))
        with unittest.mock.patch("guides.stage.ANSWER_SECONDS", 0.2):
            self.assertFalse(stage.wait("NGR Marlow", "Saved long ago", before), "an old message is no answer")
            self.bot("CTC Manager is thinking...")
            stage.show("NGR Marlow", "northgate-racing")
            self.assertFalse(stage.wait("NGR Marlow", "Saved revision 1", before), "the bot is not done yet")

    def test_given_an_old_message_when_a_form_was_open_then_it_is_no_answer(self):
        self.bot("Saved long ago", [BUTTONS])
        stage = Stage(self.browser, self.base)
        self.addCleanup(lambda: [page.context.close() for page in stage.pages.values()])
        stage.show("NGR Marlow", "northgate-racing")
        page = stage.page("NGR Marlow")
        page.evaluate("openModal({id: 'form', title: 'Picks', fields: []}, null)")
        before = stage.text("NGR Marlow")
        self.assertIn("Picks", before[0])
        page.get_by_test_id("modal-cancel").click()
        with unittest.mock.patch("guides.stage.ANSWER_SECONDS", 0.2):
            self.assertFalse(stage.wait("NGR Marlow", "Saved long ago", before))
        self.bot("Saved long ago")
        stage.show("NGR Marlow", "northgate-racing")
        self.assertTrue(stage.wait("NGR Marlow", "Saved long ago", before), "a new message with the same words is one")

    def test_given_a_picture_that_does_not_load_when_checking_then_it_is_named(self):
        stage = Stage(self.browser, self.base)
        self.addCleanup(lambda: [page.context.close() for page in stage.pages.values()])
        self.bot("Fine")
        stage.show("NGR Marlow", "northgate-racing")
        self.assertEqual([], stage.missing_pictures("NGR Marlow"))
        server.STATE.add_message(self.channel, "Lineup", attachments=[
            {"id": "1", "filename": "lineup.png", "content_type": "image/png", "url": self.base + "/attachments/1/lineup.png"}])
        stage.show("NGR Marlow", "northgate-racing")
        self.assertEqual(["/attachments/1/lineup.png"], stage.missing_pictures("NGR Marlow"))

    def test_given_a_spoiler_when_rendering_then_it_is_covered(self):
        self.bot("Case\n||[CTC INC-1]||")
        spoiler = self.open().locator("[data-testid=message] .spoiler")
        self.assertEqual("[CTC INC-1]", spoiler.text_content())
        self.assertEqual("rgba(0, 0, 0, 0)", spoiler.evaluate("e => getComputedStyle(e).color"))

    def test_given_a_message_taller_than_the_chat_when_rendering_then_its_first_line_is_shown(self):
        self.bot("Short")
        self.bot("First line\n" + "\n".join("line %d" % n for n in range(40)))
        page = self.open()
        chat, message = page.get_by_test_id("messages").bounding_box(), page.get_by_test_id("message").last.bounding_box()
        self.assertAlmostEqual(chat["y"], message["y"], delta=20)

    def test_given_bot_and_member_messages_when_rendering_then_labels_name_them(self):
        self.bot("Private")
        self.bot("Public", private=False)
        server.STATE.add_message(self.channel, "Hi", author={"id": self.member, "username": "NGR Marlow"})
        page = self.open()
        texts = page.get_by_test_id("message").all_inner_texts()
        self.assertEqual(3, len(texts))
        self.assertIn("Only you can see this", texts[0])
        self.assertIn("APP", texts[0])
        self.assertNotIn("Only you can see this", texts[1])
        self.assertNotIn("APP", texts[2])
        self.assertEqual([], self.errors)


if __name__ == "__main__":
    unittest.main()
