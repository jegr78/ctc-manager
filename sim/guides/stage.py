"""The Discord-like page as the recorder's stage: one browser context per person."""

import json
import re
import time
import urllib.request

from guides.recorder import HEIGHT, WIDTH

try:
    from playwright.sync_api import TimeoutError as PlaywrightTimeout
except ImportError:
    PlaywrightTimeout = TimeoutError

SCALE = 3
FIND_SECONDS, ANSWER_SECONDS = 5, 20
THINKING = "CTC Manager is thinking..."


class Stage:
    def __init__(self, browser, base):
        self.browser, self.base, self.pages = browser, base, {}
        with urllib.request.urlopen(base + "/sim/guild") as response:
            owner = json.loads(response.read())["owner_id"]
        with urllib.request.urlopen(base + "/sim/view/state?as=" + owner) as response:
            self.members = {member["username"]: member["id"] for member in json.loads(response.read())["members"]}

    def post(self, path, body):
        request = urllib.request.Request(self.base + path, json.dumps(body).encode(), {"Content-Type": "application/json"})
        with urllib.request.urlopen(request) as response:
            return json.loads(response.read() or b"null")

    def page(self, who):
        if who not in self.pages:
            context = self.browser.new_context(viewport={"width": WIDTH, "height": HEIGHT}, device_scale_factor=SCALE, locale="en-GB",
                                               timezone_id="Europe/London")
            context.set_default_timeout(FIND_SECONDS * 1000)
            page = self.pages[who] = context.new_page()
            page.goto("%s/guide?as=%s" % (self.base, self.members[who]))
            page.wait_for_function("window.guideReady")
        return self.pages[who]

    def show(self, who, channel):
        page = self.page(who)
        page.evaluate("guideRender()")
        entry = page.locator('.channels button[data-testid^="channel-%s"]' % channel).first
        entry.wait_for(timeout=ANSWER_SECONDS * 1000)
        entry.click()
        page.wait_for_function("name => document.querySelector('[data-testid=channel-title]').textContent.startsWith(name)", arg=channel)

    def find(self, who, kind, name):
        page = self.page(who)
        modal = page.get_by_test_id("modal")
        area = modal if modal.is_visible() else page.get_by_test_id("messages")
        if kind == "submit":
            return page.get_by_test_id("modal-submit")
        if kind == "field":
            return modal.get_by_label(re.compile("^" + re.escape(name)))
        if kind == "option":
            return page.get_by_role("option", name=name)
        if kind == "menu":
            return area.locator(".select-box").and_(page.get_by_label(name, exact=True)).last
        return area.get_by_role("button", name=name, exact=True).last

    def box(self, who, kind, name):
        found = self.find(who, kind, name)
        found.scroll_into_view_if_needed()
        return found.bounding_box()

    def click(self, who, kind, name):
        self.find(who, kind, name).click()

    def type(self, who, field, text):
        target = self.find(who, "field", field) if field else self.page(who).get_by_test_id("command-input")
        target.press_sequentially(text)

    def enter(self, who):
        self.page(who).get_by_test_id("command-input").press("Enter")

    def say(self, who, channel, text):
        found = self.page(who).evaluate("name => state.channels.find(c => c.name.startsWith(name)).id", channel)
        self.post("/sim/view/message", {"as": self.members[who], "channelId": found, "content": text})
        self.show(who, channel)

    def text(self, who):
        """The open form, if any, and every message with its ID, so that a new message with the same words counts as an answer."""
        page = self.page(who)
        modal = page.get_by_test_id("modal")
        form = [modal.inner_text()] if modal.is_visible() else []
        return form + page.get_by_test_id("message").evaluate_all("all => all.map(m => m.dataset.messageId + '\\n' + m.innerText)")

    def wait(self, who, expect, before):
        """Waits until the bot is done and a new or changed message has the expected words. Another message may follow it at any time."""
        page, end = self.page(who), time.monotonic() + ANSWER_SECONDS
        try:
            page.wait_for_function("window.guideBusy === 0", timeout=ANSWER_SECONDS * 1000)
        except PlaywrightTimeout:
            return False

        def answered():
            messages = self.text(who)
            return (not any(THINKING in message for message in messages)
                    and any(expect in message and message not in (before or ()) for message in messages))
        while expect is not None and not answered():
            if time.monotonic() > end:
                return False
            page.wait_for_timeout(100)
        return True

    def focus(self, who):
        """The dialog, the command list or the last message, whichever is in use."""
        return self.page(who).evaluate("""() => {
            const visible = selector => [...document.querySelectorAll(selector)].filter(e => e.offsetParent || e.getClientRects().length);
            const modal = visible('.modal'), hints = visible('.commands');
            const used = modal.length ? [...modal, ...visible('.modal .options')] : hints.length ? [...hints, ...visible('.composer')]
                : [...visible('.message').slice(-1).flatMap(m => [...m.querySelectorAll('.avatar, .author, .content, .row > *, .embed, .attachments, .note')]), ...visible('.messages .options')];
            if (!used.length) return {x: 0, y: 0, width: innerWidth, height: innerHeight};
            const boxes = used.map(e => e.getBoundingClientRect());
            const left = Math.max(0, Math.min(...boxes.map(b => b.left))), top = Math.max(0, Math.min(...boxes.map(b => b.top)));
            const right = Math.min(innerWidth, Math.max(...boxes.map(b => b.right))), bottom = Math.min(innerHeight, Math.max(...boxes.map(b => b.bottom)));
            return {x: left, y: top, width: right - left, height: bottom - top};
        }""")

    def area(self, who):
        """The part of the page a zoom stays in: the chat, or everything while a form is open."""
        return self.page(who).evaluate("""() => {
            const modal = document.querySelector('[data-testid=modal]').hidden === false;
            const b = document.querySelector(modal ? 'body' : '.chat').getBoundingClientRect();
            return {x: b.left, y: b.top, width: b.width, height: b.height};
        }""")

    def dialog_open(self):
        return any(page.get_by_test_id("modal").is_visible() or page.locator(".options").count() for page in self.pages.values())

    def set_time(self, instant):
        self.post("/sim/clock", {"instant": instant})

    def missing_pictures(self, who):
        """The addresses of the pictures on the page that cannot be shown."""
        return self.page(who).evaluate("""() => Promise.all([...document.images].map(image =>
            image.decode().then(() => null, () => image.naturalWidth ? null : image.getAttribute('src')))).then(all => all.filter(Boolean))""")

    def shot(self, who, path):
        self.page(who).screenshot(path=str(path), animations="disabled", caret="hide")
