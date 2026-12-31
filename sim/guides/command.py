"""Records and renders the guides; guide.sh starts it with a fresh simulation."""

import os
import pathlib
import sys

from guides import incidents, lineup, picks, roster
from guides.admin import Admin, Browser
from guides.recorder import record
from guides.season import SEASON, problems

GUIDES = {guide.name: guide for guide in (picks.GUIDE, lineup.GUIDE, roster.GUIDE, incidents.GUIDE)}
HOME = pathlib.Path(os.environ.get("CTC_SIM_HOME", pathlib.Path.home() / ".ctc-sim"))
CTC, STANDIN = "http://127.0.0.1:9096", "http://127.0.0.1:8790"
SEASON_BUILT = "2027-02-20T12:00:00Z"


def check_names():
    names = HOME / "guides/real-names.txt"
    if not names.exists():
        raise SystemExit("List the real teams and drivers in %s, one name a line, so that no invented name is a real one." % names)
    taken = problems(set(names.read_text().splitlines()))
    if taken:
        raise SystemExit("These invented names are real ones: %s" % ", ".join(taken))


def record_guide(guide):
    from playwright.sync_api import sync_playwright

    from guides.stage import Stage
    check_names()
    admin = Admin(Browser(CTC, "admin", (HOME / "secrets/admin-password").read_text().strip()), STANDIN, SEASON)
    admin.set_time(SEASON_BUILT)
    admin.restore((HOME / "catalog-seed.zip").read_bytes())
    admin.apply_environment()
    admin.build()
    guide.prepare(admin)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        print(record(guide, Stage(browser, STANDIN), HOME / "guides" / guide.name, admin))
        browser.close()


def main(action, name):
    if action == "record":
        record_guide(GUIDES[name])
    else:
        from guides.render import render
        print(render(HOME / "guides" / name, GUIDES[name]))


if __name__ == "__main__":
    main(*sys.argv[1:])
