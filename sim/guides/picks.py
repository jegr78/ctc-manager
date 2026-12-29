"""The guide for /picks."""

from guides.script import Chapter, Choose, Click, Command, Fill, Guide, Offstage, SetTime, Show, Submit

ME, MATE, TEAM = "NGR Marlow", "NGR Hawke", "northgate-racing"
RIVAL, RIVAL_TEAM, MATCH = "SLM Okafor", "silverline-motorsport", "md1-rs-ngr-vs-slm"


def prepare(admin):
    admin.set_time("2027-02-28T18:12:00Z")
    admin.open_picks()


def value(menu, option, shown=None, **more):
    return Choose(ME, menu, (option,), expect=shown or option, **more)


GUIDE = Guide(
    name="picks", title="How to submit your picks", prepare=prepare,
    facts=("Who: every member of your private team channel", "Where: in that team channel, for your home matches",
           "Until when: 14 days before the planned weekend"),
    chapters=(
        Chapter("Open the picks", (
            Command(ME, TEAM, "/picks", expect="Choose home race", caption="Type /picks in your private team channel."),
            Choose(ME, "Choose home race", ("NGR vs SLM",), expect="No confirmed submission", caption="Choose your home race.",
                   after="Here is your exact deadline, in your own time zone."),
            Click(ME, "Enter picks", expect="Choose track.", caption="Click Enter picks."),
        )),
        Chapter("Choose track and car", (
            Click(ME, "Search track catalog", expect="Season tracks", caption="Search for a track or scroll through the pages."),
            Fill(ME, "Season tracks; leave blank to show all", "Spa"),
            Submit(ME, expect="Search: Spa"),
            Choose(ME, "Choose track", ("Circuit de Spa-Francorchamps",), expect="Choose category or One-Make.", caption="Choose the track."),
            Choose(ME, "Choose category or One-Make", ("Category: Gr.3 FRs",), expect="Choose car.", caption="Choose a category or a One-Make."),
            Choose(ME, "Choose car", ("Mercedes-AMG GT3 '16",), expect="Enter race values", caption="Choose the car.",
                   after="You can use each track layout and each entry only once per season."),
        )),
        Chapter("Enter the race values", (
            Click(ME, "Open rules form", expect="Tyre wear", caption="Four short forms follow. Open the first one."),
            Fill(ME, "Laps, positive integer", "20", caption="Enter laps, tyre wear, fuel consumption and refuelling speed."),
            value("Tyre wear", "4x"), value("Fuel consumption", "2x"), value("Refuelling speed", "5 L/s"),
            Submit(ME, expect="Choose initial fuel"),
            Click(ME, "Open race strategy form", expect="Initial fuel", caption="Next are initial fuel, pit stops and the available tyres."),
            value("Initial fuel", "Default"), value("Required pit stops", "1"),
            Choose(ME, "Available dry tyres", ("Racing Hard", "Racing Medium", "Racing Soft"), several=True, expect="Racing Soft"),
            Submit(ME, expect="Choose None or mandatory"),
            Click(ME, "Open mandatory form", expect="Mandatory dry tyres", caption="Choose the mandatory tyres, or None."),
            Choose(ME, "Mandatory dry tyres", ("None", "Racing Medium"), several=True, expect="Racing Medium"),
            Submit(ME, expect="Choose time progression"),
            Click(ME, "Open time form", expect="Time of day", caption="The last form has time, start type and slipstream."),
            value("Time progression", "5x"), value("Time of day", "Afternoon"),
            value("Start type", "Grid Start With False Start Check"), value("Race slipstream", "Real"),
            Submit(ME, expect="Choose weather mode"),
        )),
        Chapter("Choose the weather", (
            Choose(ME, "Choose Preset or Custom", ("Preset",), expect="Preset weather", caption="Preset is one weather code. Custom has 6 to 8 slots in order."),
            Choose(ME, "Choose weather code", ("S05",), expect="Nothing has been saved", caption="Choose the weather code from the game."),
        )),
        Chapter("Check and confirm", (
            Click(ME, "Confirm submission", expect="Saved revision 1", caption="Check every value. Nothing is saved before you click Confirm submission.",
                  after="Your picks are saved. Until the approval you can replace them."),
        )),
        Chapter("Who can see your picks", (
            Command(MATE, TEAM, "/picks", expect="Choose home race", caption="Your team mates can open the picks, too."),
            Choose(MATE, "Choose home race", ("NGR vs SLM",), expect="Circuit de Spa-Francorchamps", after="Every team member sees the same picks and can replace them."),
            Command(RIVAL, RIVAL_TEAM, "/picks", expect="No eligible home races", caption="This is the other team. The bot shows them nothing.",
                    after="Your picks stay secret until management publishes the settings."),
        )),
        Chapter("After the approval", (
            SetTime("2027-03-01T18:30:00Z"),
            Offstage(lambda admin: admin.approve_pick()),
            Command(ME, TEAM, "/picks", expect="Choose home race", caption="Management has approved the picks."),
            Choose(ME, "Choose home race", ("NGR vs SLM",), expect="Approved picks are locked", after="Approved picks are locked. To change them, ask management to return them."),
            SetTime("2027-03-05T21:30:00Z"),
            Offstage(lambda admin: admin.post_settings()),
            Show(RIVAL, MATCH, caption="After the deadline management publishes the settings for both teams."),
        )),
    ),
    closing=("Submit at least 14 days before the planned weekend.", "Nothing is saved before you confirm.", "Approved picks are locked."),
    about="This guide shows the teams of the Community Team Cup how to submit the picks for a home match with the /picks command of the "
          "CTC Manager App on Discord.",
    headline="Submit your picks", cover="Your picks are saved. Until the approval you can replace them.",
)
