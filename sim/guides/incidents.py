"""The guide for /incidents."""

from guides.script import Chapter, Choose, Click, Command, Fill, Guide, Offstage, Say, SetTime, Show, Submit

ME, RIVAL, MATCH = "NGR Marlow", "SLM Okafor", "md1-rs-ngr-vs-slm"
THREAD = "NGR vs SLM"  # the thread's name begins with the pairing
RULING = ("**Decision**\nSLM_Pike forced NGR_Hawke off the track at Les Combes on lap 7.\n"
          "**Penalty:** 10 seconds for SLM_Pike.\nEvery penalty second also costs the team one penalty point.")


def prepare(admin):
    admin.set_time("2027-03-05T21:30:00Z")
    admin.save_setup()
    admin.post_settings()
    admin.enter_lineups()
    admin.set_time("2027-03-20T21:10:00Z")
    admin.open_reporting()


GUIDE = Guide(
    name="incidents", title="How to report an incident", prepare=prepare,
    facts=("Who: your team manager or a nominated representative", "Where: in the Match Day Channel",
           "Until when: 24 hours after the planned start"),
    chapters=(
        Chapter("Open a report", (
            Command(ME, MATCH, "/incidents", expect="New report", caption="Type /incidents in the Match Day Channel.",
                    after="Only you can see this dialog. Nobody else knows that you opened it."),
            Click(ME, "New report", expect="Nothing is saved until confirmation", caption="Click New report."),
        )),
        Chapter("Enter the incident", (
            Click(ME, "Enter report", expect="Involved drivers", caption="Click Enter report."),
            Choose(ME, "Involved drivers", ("Hawke", "Pike"), several=True, expect="Pike", caption="Select all involved drivers of both teams."),
            Fill(ME, "Replay timestamp, e.g. 00:13.500", "16:42.300", caption="Enter the time from the replay."),
            Fill(ME, "Description", "Lap 7, Les Combes. Pike turns in while Hawke is alongside on the inside and forces Hawke off the track.",
                 caption="Describe what happened, briefly and without blame."),
            Fill(ME, "Additional footage / links", "https://example.com/ngr-hawke-lap-7", caption="Add a link to your footage."),
            Submit(ME, expect="Review incident report"),
        )),
        Chapter("Check and confirm", (
            Click(ME, "Confirm report", expect="Your report is saved", caption="Read the report. Nothing is saved before you click Confirm report."),
            Show(RIVAL, MATCH, expect="An incident report has been received", caption="This is what the other team sees.",
                 after="The Match Day Channel only learns that there is a report. Details stay private until the deadline."),
        )),
        Chapter("Change or withdraw a report", (
            Command(ME, MATCH, "/incidents", expect="My reports", caption="Until the deadline you can change your report. Type /incidents again."),
            Click(ME, "My reports", expect="Your saved reports", caption="Click My reports."),
            Choose(ME, "My reports", ("Revision 1",), expect="Withdraw report", caption="Choose the report.",
                   after="Edit report changes it. Withdraw report takes it back."),
        )),
        Chapter("After the deadline", (
            SetTime("2027-03-21T19:05:00Z"),
            Show(ME, THREAD, expect="Les Combes", caption="After the deadline every report gets its own thread in the Match Day Channel.",
                 after="It names the reporting team, not the person."),
            Say(RIVAL, THREAD, "Pike here gave the inside line. We add the onboard video from our side.", caption="Drivers and teams can answer and add footage there."),
            Say(ME, THREAD, "Thank you. Hawke was alongside before the turn in point."),
        )),
        Chapter("The ruling", (
            SetTime("2027-03-22T19:30:00Z"),
            Offstage(lambda admin: admin.publish_ruling(RULING)),
            Show(ME, THREAD, expect="10 seconds", caption="The stewards publish their ruling in the same thread.",
                 after="Every penalty second also costs your team one penalty point."),
        )),
    ),
    closing=("Report within 24 hours after the planned start.", "Nothing is saved before you confirm.", "Stay calm and stick to the facts."),
    about="This guide shows the teams of the Community Team Cup how to report an incident with the /incidents command of the CTC Manager App "
          "on Discord, and what happens with the report afterwards.",
    headline="Report an incident", cover="Edit report changes it. Withdraw report takes it back.",
)
