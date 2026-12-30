"""The guide for /lineup."""

from guides.script import Chapter, Choose, Click, Command, Fill, Guide, Submit

ME, TEAM = "NGR Marlow", "northgate-racing"


def prepare(admin):
    admin.set_time("2027-03-05T21:30:00Z")
    admin.save_setup()
    admin.post_settings()
    admin.set_time("2027-03-18T19:04:00Z")


GUIDE = Guide(
    name="lineup", title="How to submit your lineup", prepare=prepare,
    facts=("Who: every member of your Private Team Channel", "Where: in your Private Team Channel, for home and away matches",
           "Until when: one hour before the start"),
    chapters=(
        Chapter("Open the lineup", (
            Command(ME, TEAM, "/lineup", expect="Choose a race", caption="Type /lineup in your Private Team Channel."),
            Choose(ME, "Choose a race", ("NGR vs SLM",), expect="No confirmed lineup", caption="Choose the race.",
                   after="The race start is in Berlin time. The deadline is in your own time zone."),
            Click(ME, "Enter lineup", expect="Selected 0/6", caption="Click Enter lineup."),
        )),
        Chapter("Choose your drivers", (
            Choose(ME, "Select drivers", ("NGR_Marlow", "NGR_Hawke", "NGR_Lindqvist", "NGR_Tamsin", "NGR_Reyes"), several=True,
                   expect="Selected 5/6", caption="Open the list and select your drivers. A lineup has six."),
        )),
        Chapter("Add a new driver", (
            Click(ME, "New driver", expect="PSN ID", caption="Is a driver missing in the list? Click New driver."),
            Fill(ME, "PSN ID", "NGR_Falk", caption="Enter the PSN ID exactly as it is written in the game."),
            Submit(ME, expect="Selected 6/6", caption="Click Submit.",
                   after="The new driver is in the lineup. Management registers new drivers."),
        )),
        Chapter("Check and confirm", (
            Click(ME, "Review lineup", expect="Nothing has been saved", caption="Click Review lineup.", after="Check all six names."),
            Click(ME, "Confirm lineup", expect="Saved revision 1", caption="Nothing is saved before you click Confirm lineup.",
                  after="The lineup is saved, with the time and the name of the sender."),
        )),
        Chapter("Change the lineup later", (
            Command(ME, TEAM, "/lineup", expect="Choose a race", caption="You can change the lineup until the deadline. Type /lineup again."),
            Choose(ME, "Choose a race", ("NGR vs SLM",), expect="Current lineup", caption="Choose the race.",
                   after="Every member of the Private Team Channel sees the saved lineup here."),
            Click(ME, "Replace lineup", expect="Selected 6/6", caption="Click Replace lineup."),
            Choose(ME, "Select drivers", ("NGR_Reyes", "NGR_Kolb"), several=True, expect="NGR_Kolb",
                   caption="Remove one driver and select another one."),
            Click(ME, "Review lineup", expect="Nothing has been saved", caption="Review the lineup again."),
            Click(ME, "Confirm lineup", expect="Saved revision 2", caption="Click Confirm lineup.", after="The last confirmed lineup counts."),
        )),
        Chapter("Fewer than six drivers", (
            Command(ME, TEAM, "/lineup", expect="Choose a race", caption="What if you have fewer than six drivers?"),
            Choose(ME, "Choose a race", ("NGR vs SLM",), expect="Current lineup"),
            Click(ME, "Replace lineup", expect="Selected 6/6"),
            Choose(ME, "Select drivers", ("NGR_Kolb",), several=True, expect="Selected 5/6", caption="You can submit a smaller lineup, too."),
            Click(ME, "Review lineup", expect="Confirm with 5 of 6 drivers", caption="Click Review lineup.",
                  after="The button shows the number of drivers, so nobody sends a short lineup by mistake."),
        )),
    ),
    closing=("Submit at least one hour before the start.", "Nothing is saved before you confirm.", "The last confirmed lineup counts."),
    about="This guide shows the teams and drivers of the Community Team Cup how to submit and change a lineup with the /lineup command "
          "of the CTC Manager App on Discord.",
    headline="Submit your lineup", cover="The lineup is saved, with the time and the name of the sender.",
)
