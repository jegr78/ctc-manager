"""The guide for /roster."""

from guides.script import Chapter, Choose, Click, Command, Fill, Guide, Offstage, SetTime, Show, Submit

ME, TEAM = "NGR Marlow", "northgate-racing"


def prepare(admin):
    admin.set_time("2027-03-01T19:00:00Z")


GUIDE = Guide(
    name="roster", title="How to manage your roster", prepare=prepare,
    facts=("Who: team managers with the Team Manager role on Discord", "Where: in your Private Team Channel", "When: at any time during the season"),
    chapters=(
        Chapter("Open the roster", (
            Command(ME, TEAM, "/roster", expect="Active: ", caption="Type /roster in your Private Team Channel.",
                    after="You see your active drivers and the requests that wait for approval. Nobody else sees this dialog."),
        )),
        Chapter("Add a known driver", (
            Click(ME, "Add driver", expect="PSN ID", caption="Click Add driver."),
            Fill(ME, "PSN ID", "Halvorsen", caption="Type the PSN ID. A part of it is enough for a driver the league knows."),
            Submit(ME, expect="These drivers already exist", caption="Click Submit."),
            Choose(ME, "Choose a driver", ("Halvorsen_GT",), expect="add Halvorsen_GT", caption="Choose the driver.",
                   after="The change is on your list. It is not sent yet."),
        )),
        Chapter("Add a new driver", (
            Click(ME, "Add driver", expect="PSN ID", caption="Is a driver new to the league? Click Add driver again."),
            Fill(ME, "PSN ID", "NGR_Falk", caption="Enter the PSN ID exactly as it is written in the game."),
            Submit(ME, expect="add NGR_Falk", caption="Click Submit.", after="Nobody has this PSN ID yet, so this is a new driver."),
        )),
        Chapter("Change a PSN ID", (
            Click(ME, "Change PSN ID", expect="Choose the driver whose PSN ID changed", caption="Does a driver have a new PSN ID? Click Change PSN ID."),
            Choose(ME, "Choose a driver", ("NGR_Ashby",), expect="New PSN ID", caption="Choose the driver."),
            Fill(ME, "New PSN ID", "NGR_Ashby27", caption="Enter the new PSN ID."),
            Submit(ME, expect="rename NGR_Ashby", caption="Click Submit.", after="The driver keeps all earlier results."),
        )),
        Chapter("Remove a driver", (
            Click(ME, "Remove driver", expect="Choose the driver to remove", caption="Click Remove driver."),
            Choose(ME, "Choose a driver", ("NGR_Vance",), expect="remove NGR_Vance", caption="Choose the driver.",
                   after="Without results this season, the driver is free for other teams. With results, the driver stays bound to your team."),
        )),
        Chapter("Send the changes", (
            Click(ME, "Send 4 changes", expect="4 changes sent", caption="Check your list. Nothing is sent before you click Send.",
                  after="Management decides about every change. Until then, the roster stays as it is."),
        )),
        Chapter("Withdraw a request", (
            Command(ME, TEAM, "/roster", expect="Waiting for approval", caption="Did you change your mind? Type /roster again."),
            Click(ME, "Withdraw request", expect="Choose the requests to withdraw", caption="Click Withdraw request."),
            Choose(ME, "Choose requests", ("remove NGR_Vance",), several=True, expect="1 request withdrawn",
                   caption="Choose the request. It is withdrawn at once.", after="NGR_Vance stays in the roster."),
        )),
        Chapter("The decision", (
            SetTime("2027-03-02T18:30:00Z"),
            Offstage(lambda admin: admin.approve_requests("Add Halvorsen_GT", "Rename NGR_Ashby to NGR_Ashby27")),
            Show(ME, TEAM, expect="approved", caption="The decision arrives in your Private Team Channel."),
            Offstage(lambda admin: admin.reject_request("Add NGR_Falk", "We cannot find this PSN ID. Please check the spelling.")),
            Show(ME, TEAM, expect="rejected", caption="A rejection names the reason. Correct the change and send it again."),
            Command(ME, TEAM, "/roster", expect="NGR_Ashby27", caption="Type /roster to see your new roster."),
        )),
    ),
    closing=("Management approves every change.", "Nothing is sent before you click Send.", "Short of drivers on race day? Use /lineup."),
    about="This guide shows the team managers of the Community Team Cup how to add, rename and remove the drivers of their team with the "
          "/roster command of the CTC Manager App on Discord.",
    headline="Manage your roster", cover="Management decides about every change. Until then, the roster stays as it is.",
)
