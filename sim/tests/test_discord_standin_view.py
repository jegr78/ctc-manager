import json
import pathlib
import struct
import sys
import unittest
import urllib.request
import uuid
import zlib

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from discord_standin import server  # noqa: E402

try:
    from playwright.sync_api import sync_playwright
except ImportError:
    sync_playwright = None

AT_END = "() => { const l = document.querySelector('[data-testid=messages]');" \
         " return l.getBoundingClientRect().bottom <= innerHeight" \
         " && l.scrollHeight - l.scrollTop - l.clientHeight <= 1; }"


def tall_png(width=400, height=1600):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    rows = b"".join(b"\x00" + b"\x40\x40\x40" * width for _ in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


@unittest.skipIf(sync_playwright is None, "the view test needs Python Playwright")
class StandinViewTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.standin = server.start("127.0.0.1", 0, "http://127.0.0.1:9")
        cls.base = "http://127.0.0.1:%d" % cls.standin.server_port

    @classmethod
    def tearDownClass(cls):
        cls.standin.shutdown()
        cls.standin.server_close()

    def setUp(self):
        urllib.request.urlopen(urllib.request.Request(self.base + "/sim/reset", method="POST")).close()
        self.channel = next(c["id"] for c in server.STATE.guild["channels"] if c["name"] == "announcements")
        request = urllib.request.Request(self.base + "/api/v10/channels/%s/webhooks" % self.channel,
                                         data=json.dumps({"name": "CTC"}).encode(), method="POST",
                                         headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(request) as response:
            self.hook = json.loads(response.read())

    def post(self, content, png=None):
        boundary = uuid.uuid4().hex
        raw = ("--%s\r\nContent-Disposition: form-data; name=\"payload_json\"\r\nContent-Type: application/json"
               "\r\n\r\n%s\r\n" % (boundary, json.dumps({"content": content}))).encode()
        if png:
            raw += ("--%s\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\"scores.png\"\r\n"
                    "Content-Type: image/png\r\n\r\n" % boundary).encode() + png + b"\r\n"
        raw += ("--%s--\r\n" % boundary).encode()
        urllib.request.urlopen(urllib.request.Request(
            self.base + "/api/webhooks/%s/%s?wait=true" % (self.hook["id"], self.hook["token"]), data=raw,
            method="POST", headers={"Content-Type": "multipart/form-data; boundary=" + boundary})).close()

    def test_given_a_long_channel_when_a_graphic_is_posted_then_the_view_shows_the_newest_post(self):
        # given
        admin = next(m["id"] for m in server.STATE.guild["members"] if m["username"] == "admin")
        self.post("Team card", tall_png())
        for n in range(30):
            self.post("Message %d" % n)
        with sync_playwright() as pw:
            browser = pw.chromium.launch()
            try:
                page = browser.new_page(viewport={"width": 1280, "height": 720})
                page.goto("%s/view?as=%s&channel=%s" % (self.base, admin, self.channel))
                page.wait_for_function("() => document.querySelectorAll('[data-testid=message]').length === 31"
                                       " && Array.from(document.images).every(i => i.complete)")
                self.assertTrue(page.evaluate(AT_END), "opening a channel shows its newest post")

                # when
                self.post("Provisional scores", tall_png())
                page.wait_for_function("() => document.querySelectorAll('[data-testid=message]').length === 32"
                                       " && Array.from(document.images).every(i => i.complete)")

                # then
                self.assertTrue(page.evaluate(AT_END), "a new post with a graphic that loads late stays in view")
                height = page.evaluate("() => document.querySelectorAll('.attachment img')[1].clientHeight")
                list_height = page.evaluate("() => document.querySelector('[data-testid=messages]').clientHeight")
                self.assertLessEqual(height, list_height, "a tall graphic fits the message list")
            finally:
                browser.close()


if __name__ == "__main__":
    unittest.main()
