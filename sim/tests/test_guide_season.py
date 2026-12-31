import pathlib
import re
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from guides import season  # noqa: E402
from guides.admin import Admin, AdminError, Form, Page  # noqa: E402

PAGE = """<html><body><div class="alert alert-success">Saved</div>
<a href="/admin/teams/42" class="detail-link"><strong>NGR</strong></a>
<form action="/admin/teams/search"><input name="q" value="x"></form>
<form action="/admin/teams/save#top" method="post"><input type="hidden" name="_csrf" value="t0"><input name="name" value="Old">
<input type="checkbox" name="active" value="true" checked><input type="checkbox" name="other" value="true"><input name="off" value="1" disabled>
<select name="role"><option value="">None</option><option value="7" selected>Seven</option></select>
<select name="rules"><option value="A">Rule A</option><option value="B">Rule B</option></select>
<textarea name="text">line &amp; more</textarea><button type="submit" name="action" value="save">Save</button></form></body></html>"""


class FakeBrowser:
    """Serves fixed pages and notes what is submitted; an answer may be an error."""

    def __init__(self, pages, answers=()):
        self.pages, self.answers, self.sent = pages, list(answers), []

    def send(self, path):
        return "http://ctc" + path, self.pages[path]

    def open(self, path, notices=False):
        page = Page("http://ctc" + path, self.pages[path])
        if page.error() and not notices:
            raise AdminError(page.error())
        return page

    def submit(self, form, **values):
        self.sent.append((form.action.removeprefix("http://ctc"), dict(form.data(**values))))
        self.pairs = form.data(**values)
        answer = self.answers.pop(0) if self.answers else ""
        if isinstance(answer, Exception):
            raise answer
        return Page(form.action, answer)


def admin(pages, answers=(), **known):
    made = Admin.__new__(Admin)
    made.browser, made.season = FakeBrowser(pages, answers), season.SEASON
    vars(made).update(known)
    return made


def form(action, *fields):
    return '<form method="post" action="%s">%s</form>' % (action, "".join('<input name="%s" value="%s">' % field for field in fields))


class GuideSeasonTest(unittest.TestCase):

    def test_given_the_season_when_reading_then_it_follows_the_rules_of_2027(self):
        s = season.SEASON
        self.assertEqual((11, 10), (len(s.categories), len(s.one_makes)))
        self.assertEqual(["2027-03-19", "2027-04-16", "2027-05-14", "2027-06-18", "2027-08-20", "2027-09-17", "2027-10-22", "2027-11-19"],
                         [day.isoformat() for day in s.matchdays])
        self.assertTrue(all(day.weekday() == 4 for day in s.matchdays), "every matchday starts on a Friday")
        self.assertEqual("2027-03-05T22:00", s.pick_deadline, "14 days before the Friday, in Berlin time")
        self.assertEqual("2027-03-20T19:00", s.start, "UK time is UTC in March")
        self.assertEqual("2027-03-21T20:00", s.report_deadline, "24 hours after the start, in Berlin time")

    def test_given_the_teams_when_reading_then_twelve_places_and_enough_unique_drivers(self):
        s = season.SEASON
        self.assertEqual(12, sum(len(team.subs) or 1 for team in s.teams))
        drivers = [driver for team in s.teams for driver in team.drivers]
        self.assertEqual(len(drivers), len(set(name.lower() for name in drivers)))
        self.assertTrue(all(3 <= len(name) <= 16 for name in drivers), drivers)
        self.assertEqual({"NGR": 8, "SLM": 8, "CDG": 12}, {t.short: len(t.drivers) for t in s.teams if len(t.drivers) != 6})
        self.assertEqual(6, len(s.pairings))
        self.assertEqual(("NGR", "SLM"), s.pairings[0])
        places = [short for team in s.teams for short in ([sub[1] for sub in team.subs] or [team.short])]
        self.assertEqual(sorted(places), sorted(short for pairing in s.pairings for short in pairing))

    def test_given_the_setup_when_checking_then_it_obeys_the_rulebook(self):
        s, setup = season.SEASON, season.SEASON.setup
        self.assertIn(setup.entry, [entry.label for entry in s.categories])
        self.assertNotIn(setup.track, s.excluded_tracks)
        self.assertEqual(38, len(s.excluded_tracks))
        self.assertTrue(set(setup.mandatory) <= set(setup.available) <= {"RH", "RM", "RS"})
        self.assertTrue(1 <= setup.tyre_wear <= 7 and 1 <= setup.fuel <= 6 and 1 <= setup.refuelling <= 10 and 0 <= setup.pit_stops <= 2)
        self.assertIn(setup.initial_fuel, ["Default", *(str(value) for value in range(30, 91, 10))])
        self.assertTrue(40 <= setup.laps * setup.lap_seconds / 60 <= 50)

    def test_given_real_names_when_checking_then_a_match_is_found_despite_case_and_spaces(self):
        self.assertEqual([], season.problems(set()))
        self.assertEqual([], season.problems({"Somebody Else Racing", ""}))
        self.assertEqual(["Northgate Racing"], season.problems({"northgate  RACING"}))
        self.assertEqual(["NGR_Hawke"], season.problems({"ngr hawke"}))
        self.assertEqual(["Halvorsen_GT"], season.problems({"halvorsen gt"}))

    def test_given_a_page_when_reading_a_form_then_it_holds_what_a_browser_would_send(self):
        form = Page("http://ctc/admin/teams/42/edit", PAGE).form("/admin/teams/save")
        self.assertEqual("http://ctc/admin/teams/save", form.action)
        self.assertEqual([("_csrf", "t0"), ("name", "Old"), ("active", "true"), ("role", "7"), ("rules", "A"), ("text", "line & more")], form.data())
        self.assertEqual([("_csrf", "t0"), ("role", "7"), ("rules", "B"), ("text", "line & more"), ("name", "New"), ("other", "true"), ("other", "x")],
                         sorted(form.data(name="New", active=None, rules="B", other=["true", "x"]),
                                key=lambda pair: ["_csrf", "role", "rules", "text", "name", "other"].index(pair[0])))
        self.assertEqual("B", form.option("rules", "Rule B"))
        with self.assertRaisesRegex(AdminError, "Rule C"):
            form.option("rules", "Rule C")

    def test_given_a_field_the_form_lacks_when_filling_then_it_is_refused(self):
        form = Form("http://ctc/x", [("name", "Old")], {}, {"name"})
        with self.assertRaisesRegex(AdminError, "nmae"):
            form.data(nmae="New")

    def test_given_a_page_when_looking_for_links_and_errors_then_both_are_read_from_the_markup(self):
        page = Page("http://ctc/admin/teams", PAGE)
        self.assertEqual("42", page.link_id("/admin/teams/", "NGR"))
        self.assertIsNone(page.error())
        rows = Page("http://ctc/x", '<div data-teams="NGR SLM"><a href="/admin/races/9/lineup">1</a><div><a href="/admin/matches/7">Detail</a></div></div>'
                                    '<div data-teams="CDG Gold WVR"><a href="/admin/matches/8">Detail</a></div>')
        self.assertEqual({"NGR SLM": "7", "CDG Gold WVR": "8"}, rows.matches)
        self.assertEqual("Name is taken", Page("http://ctc/x", '<p class="field-error"> Name is <b>taken</b></p>').error())
        self.assertEqual("No access", Page("http://ctc/x", '<div class="alert alert-error"><span>No access</span></div>').error())
        self.assertIsNone(Page("http://ctc/x", '<p class="field-error"></p>').error())
        self.assertIsNone(Page("http://ctc/x", '<div class="field-error" id="pool-problems"><p class="field-error">Add an entry</p></div>').error(),
                          "the pool editor always lists what is still to do")

    def test_given_an_entry_without_cars_when_saving_then_the_error_names_the_entry(self):
        page = form("/admin/seasons/5/car-pool/entries/save", ("label", ""), ("clauses[0].category", ""), ("clauses[0].drivetrain", ""),
                    ("clauses[0].modelYear", ""), ("action", "")).replace("</form>", '<select name="clauses[0].category"><option value="GR_B">Gr.B</option></select></form>')
        a = admin({"/edit": page}, [AdminError("No cars match")], edit="/edit")
        with self.assertRaisesRegex(AdminError, "Pool entry Gr.B: No cars match"):
            a.pool_entry("Gr.B", lambda f: a.clauses(f, season.Entry("Gr.B", (("Gr.B", "", ""),))))

    def test_given_a_track_without_times_of_day_when_checking_then_the_missing_data_is_named(self):
        page = '<form method="post" action="/admin/tracks/9/environment"><textarea name="timeOfDayText">%s</textarea></form>'
        with self.assertRaisesRegex(AdminError, "Apply the track environment data"):
            admin({"/admin/tracks/9/edit": page % ""}, track_id="9").check_environment()
        admin({"/admin/tracks/9/edit": page % "Late Morning\nAfternoon"}, track_id="9").check_environment()

    def test_given_an_excluded_track_the_catalog_lacks_when_choosing_tracks_then_it_is_named(self):
        def catalog(names):
            return "".join('<a href="/admin/tracks/%036x">%s</a>' % (n, name) for n, name in enumerate(names))
        names = [season.SEASON.setup.track, *sorted(season.EXCLUDED_TRACKS)]
        self.assertEqual(["%036x" % 0], admin({"/admin/tracks": catalog(names)}).permitted_tracks())
        with self.assertRaisesRegex(AdminError, re.escape(names[-1])):
            admin({"/admin/tracks": catalog(names[:-1])}).permitted_tracks()

    def test_given_submitted_picks_when_approving_then_the_shown_revision_is_approved(self):
        a = admin({"/admin/matchday-picks/3": form("/admin/matchday-picks/3/decision", ("expectedVersion", "4"), ("revisionNumber", "2"),
                                                   ("action", "RETURN"), ("reason", ""), ("replaceExisting", ""))
                   + '<p class="alert alert-error">Existing internal settings differ.</p>'}, race_id="3")
        a.approve_pick()
        self.assertEqual([("/admin/matchday-picks/3/decision", {"expectedVersion": "4", "revisionNumber": "2", "action": "APPROVE", "reason": "Approved.",
                                                                 "replaceExisting": "true"})],
                         a.browser.sent)

    def test_given_the_filmed_teams_when_entering_lineups_then_six_drivers_of_each_are_fielded(self):
        names = [name for short in ("NGR", "SLM") for name in season.SEASON.team(short).drivers]
        listed = "".join('<a href="/admin/drivers/%d">%s</a>' % (n, name) for n, name in enumerate(names))
        boxes = "".join('<input type="checkbox" name="driver_%d" value="t">' % n for n in range(len(names)))
        a = admin({"/admin/drivers": listed, "/admin/races/3/lineup": '<form method="post" action="/admin/races/3/lineup">%s</form>' % boxes},
                  race_id="3", teams={"NGR": "n", "SLM": "s"})
        a.enter_lineups()
        self.assertEqual({**{"driver_%d" % n: "n" for n in range(6)}, **{"driver_%d" % n: "s" for n in range(8, 14)}}, a.browser.sent[0][1])

    def test_given_an_unbound_match_when_opening_reports_then_it_is_bound_and_the_berlin_deadline_set(self):
        a = admin({"/admin/matches/7/incidents": form("/admin/matches/7/incidents/bind", ("channelId", "1"))},
                  [form("/admin/incident-contexts/8/window/open", ("deadline", ""), ("offset", ""), ("reason", ""))], match_id="7")
        a.open_reporting()
        self.assertEqual(["/admin/matches/7/incidents/bind", "/admin/incident-contexts/8/window/open"], [path for path, _ in a.browser.sent])
        self.assertEqual({"deadline": "2027-03-21T20:00", "offset": "+01:00", "reason": ""}, a.browser.sent[1][1])

    def test_given_a_reported_case_when_ruling_then_the_text_is_saved_and_that_version_published(self):
        a = admin({"/admin/matches/7/incidents": '<p class="alert alert-error">The cutoff has passed.</p><a href="/admin/incidents/6">INC-1</a>',
                   "/admin/incidents/6": form("/admin/incidents/6/ruling/save", ("expectedVersion", "0"), ("text", ""))},
                  [form("/admin/incidents/6/ruling/publish", ("rulingVersion", "1"))], match_id="7")
        a.publish_ruling("10 seconds")
        self.assertEqual([("/admin/incidents/6/ruling/save", {"expectedVersion": "0", "text": "10 seconds"}),
                          ("/admin/incidents/6/ruling/publish", {"rulingVersion": "1"})], a.browser.sent)

    REQUESTS = "".join("""<label><input type="checkbox" name="selected" form="approve-selected" value="%s|FREE:%s"><strong>%s</strong></label>
<form method="post" action="/admin/roster-requests/%s/approve"><button type="submit" disabled hidden></button><input type="hidden" name="token" value="FREE:%s">
<input type="text" name="reason" value=""><button type="submit" aria-label="Approve: %s">Approve</button>
<button type="submit" formnovalidate formaction="/admin/roster-requests/%s/reject" aria-label="Reject: %s">Reject</button></form>"""
                       % (n, n, title, n, n, title, n, title) for n, title in ((1, "Add A_One"), (2, "Add A_Two"), (3, "Rename B to C"))) + \
        '<form id="approve-selected" method="post" action="/admin/roster-requests/approve-selected"><input name="generation" value="0"></form>'

    def test_given_open_roster_requests_when_approving_some_then_they_are_sent_together(self):
        a = admin({"/admin/roster-requests": self.REQUESTS})
        a.approve_requests("Add A_One", "Rename B to C")
        self.assertEqual("/admin/roster-requests/approve-selected", a.browser.sent[0][0])
        self.assertEqual([("generation", "0"), ("selected", "1|FREE:1"), ("selected", "3|FREE:3")], a.browser.pairs)
        with self.assertRaisesRegex(AdminError, "Add Nobody"):
            a.approve_requests("Add A_One", "Add Nobody")

    def test_given_an_open_roster_request_when_rejecting_then_its_token_and_the_reason_are_sent(self):
        a = admin({"/admin/roster-requests": self.REQUESTS})
        a.reject_request("Add A_Two", "Not found")
        self.assertEqual([("/admin/roster-requests/2/reject", {"token": "FREE:2", "reason": "Not found"})], a.browser.sent)
        with self.assertRaisesRegex(AdminError, "Add Nobody"):
            a.reject_request("Add Nobody", "Not found")


if __name__ == "__main__":
    unittest.main()
