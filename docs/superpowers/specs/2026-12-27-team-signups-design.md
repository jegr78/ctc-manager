# Team signups design

Status: approved by the owner on 2026-12-27.

## Intent

Teams sign up for a CTC season through a Google Form ("CTC - Team Signup - 2027"). It asks for the
team name, a team manager, a team steward and optional broadcasters. The owner then creates each
team by hand. The form moves to the public website, and signups are approved or rejected in the
CTC admin, which puts an approved team into its season.

## Goals

- A signup page on the public website that names its season and shows whether signups are open.
- The owner opens and closes signups per season.
- Approving a signup creates the team or reuses a known one and adds it to the season.
- The admin shows the number of open signups on every page. Discord announces each new one.
- Managers, stewards and broadcasters are stored per team and season and can be linked to
  Discord users.

## Non-goals

- Accounts, a login or an edit link for applicants.
- An email or other contact field. The league contacts a team through Discord.
- Automatic messages to applicants about the decision.
- Driver signups.
- Discord roles or permissions derived from a linked person.
- Importing the answers of the Google Form.

## Anti-goals

- The admin, its login or any signup data becomes reachable from the internet.
- A signup changes a team, a season or the website before the owner approves it.
- A signup gets lost without the applicant noticing.
- The approval alters the look of a past season.

## Decided by the owner

- The form is part of the public website, not a page on the Box.
- Fields: name, short name, brand colors (optional), logo (optional), team managers, team stewards,
  team broadcasters.
- Brand colors offer the same input as the admin: picker with hex and RGB.
- No contact field. At least one person of the team must be on the CTC Discord server. The others
  need not be, and links can be added later by hand.
- The form refers to a season and knows whether its signups are open or closed.
- Only one season can be open for signups at a time.
- The number of people per role is not limited.
- Every competing team signs up on its own, also when a community enters several, such as MRL 1 and
  MRL 2. Each has its own manager and steward.
- Rejected signups stay until the owner deletes them.

## Approaches

1. **Page on the website, data sent to the Box (chosen).** The static page loads the signup state
   from the Box and posts the form there. Applicants stay on the CTC website. The Box must allow
   requests from the website's origin.
2. Page served by the Box next to `/live`. Less work, because page and data share one origin, but
   applicants land on the Box's address and see no page at all while it is down.
3. Keep the Google Form and import its answers. Rejected: it keeps the tool the owner wants to drop
   and cannot take the state of a season into account.

## Constraints

- The website is static and published to GitHub Pages. It is not live yet.
- Tailscale Funnel publishes only `/live` on port 443 of the Box. Funnel exposes every path below a
  published one, so signups need a path of their own, and the admin on 9443 stays Tailnet only.
- The app has one admin login and no roles.
- Every Discord call obeys `OutboundPolicy`. `recovery-check` turns outbound traffic off.
- `SeasonTeam` already overrides colors and logo per season. An unset override falls back to the
  team, so a changed team value also changes past seasons that have no override.
- Discord's member search needs no privileged intent according to its documentation. It finds
  members whose username or nickname starts with the search text.

## Design

### Season setting

A season gets "Team signups": a switch (closed by default) and an optional closing time. The time is
entered and shown like race times and stored in UTC. Signups are open while the switch is on and the
closing time has not passed. At most one season can be open. Opening a second one is rejected with
the name of the open season.

### Public page

`signup.html` sits at the site root and is linked as "Team signup" in the navigation. The page
exists while the public signup address is configured (`ctc.signup.public-base-url`), independent of
the state of a season, so opening or closing needs no new publication.

On load the page asks the Box for the state:

| State | Page |
|---|---|
| open | Title "Team signup 2027", closing time if set, the form |
| closed or no open season | "Signups are closed." |
| Box does not answer | "Signups are currently unavailable. Please try again later." |
| no JavaScript | "This form needs JavaScript." |

```
Team signup 2027                               open until 31 Jan 2027
Team name *            [                    ]
Short name *           [        ]
Primary color          [picker] [ #hex   ]
Secondary color        [picker] [ #hex   ]
Accent color           [picker] [ #hex   ]
Logo                   [ choose file ]

Team manager *         [ name ]   Discord name [            ]   + add
Team steward *         [ name ]   Discord name [            ]   + add
Broadcaster            [ name ]   Discord name [            ]   + add

                       [ Sign up ]
```

- One manager and one steward are required and may be the same person. Broadcasters are optional.
  A role takes any number of people.
- Primary, secondary and accent color are entered as on the admin's team page: the browser's color
  picker, whose panel offers RGB or HSL depending on the browser, next to a hex field. Both stay in
  step. A color counts as given only after the applicant chose one, so the picker's default is never
  sent.
- A Discord name is optional per person, but at least one person must have one. The page states that
  this person must be on the CTC Discord server and links to the invitation the Google Form uses,
  `https://discord.gg/Wh56Z8eg93`. The address is configurable.
- The page says that only the league's administration sees the names and that they are never published.
- After sending, the page confirms with the team name. On an error the input stays, and the message
  names the field.

### Public endpoints

`GET /signup/state` returns the state, the season name and the closing time.
`POST /signup` takes the form as multipart data. Both live in a security chain of their own that
permits exactly these two requests, holds no session and never answers with the admin error page,
like `/live`.

- The browser may call them only from the website's origin, taken from `ctc.site.public-base-url`.
  This does not stop scripts, so the server checks everything itself.
- The server rejects a signup when the season is closed, even if the page was opened before.
- Text is trimmed and limited: team name 100 characters, short name 10, person and Discord name 64.
  Colors must be hex values.
- The logo may be PNG, JPEG, WebP or AVIF up to 2 MB. The server decodes it, limits its dimensions to
  4096 by 4096 pixels and stores a newly encoded PNG. SVG is not accepted. The decoding comes from
  `2026-12-27-image-formats-design.md`, which is built first.
- A whole request may be 3 MB, which bounds its size without a limit on people.
- One client may send 5 signups per hour, and a season holds at most 200 open signups. A hidden
  field that people leave empty catches simple bots.
- The same team name or short name, ignoring case, can have only one open signup per season. A
  second one is rejected with "already signed up".

### Data

- `team_signups`: season, status (`OPEN`, `APPROVED`, `REJECTED`), the submitted fields, logo file,
  time of submission and decision, internal reason, resulting season team.
- `team_signup_people`: signup, role (`MANAGER`, `STEWARD`, `BROADCASTER`), name, Discord name,
  Discord user ID.
- `season_team_people`: season team, role, name, Discord user ID. Approval copies the people here,
  and the team dialog on the season page edits them afterwards.

One new migration adds the tables and the season setting. All three tables and the logo files are
part of the backup, with a new schema version. Older archives restore with signups closed.

### Admin

"Signups" is a new entry under "League management" with the number of open signups beside it. The
list has a season choice and the groups Open, Approved and Rejected.

The review page shows all fields and lets the owner correct them.

- **Team.** When the name or short name equals that of a team, ignoring case, the page suggests it.
  A parent team and its sub-team can share a short name, so the page lists every match. The owner
  confirms one, picks another or chooses "New team". Nothing is matched silently.
- **Community.** A new team can be assigned to an existing parent team. Only the signed up team joins
  the regular phase; the parent joins the season as it does today. A new community with several
  teams needs its parent team created first.
- **People.** Each person has a Discord search that starts with the submitted Discord name. The
  owner picks the user or leaves the person without a link. A failed search shows a message, and a
  user ID can be entered instead.
- **Approve** is possible once one person is linked. In one transaction it creates or reuses the
  team, adds it to the season through `SeasonManagementService.addTeamToSeason` and copies the
  people. A team already in the season is reused and does not lose people it has.
- **Colors and logo.** A new team takes them. For a known team they are written to the season's
  overrides, only when the ticks are set, which the page preselects for what the signup gives, so past seasons keep their look.
- **Reject** takes an optional internal reason. It does not save corrections, and the page says so. "Reopen" sets a rejected signup back to open.
  "Delete" removes a rejected signup with its people and logo after a confirmation.
- An approved signup cannot be reopened. The team leaves the season as before: first out of the
  phases, then on the season page.
- Group and rating are set as before.
- A season with open signups cannot be deleted. Decided signups go with it.
- When a team is replaced in the season, its people move to the successor.
- The team dialog refuses an edited list of people when the team got other people after the page was opened.

A signup can be approved or rejected after signups were closed. Only new ones stop.

### Discord notification

The Discord settings get a "Signups channel ID"; the owner chose `#system-messages`
(1147530323677171825). After a signup is stored, the bot posts the team name, the season and the
number of open signups there, with mentions disabled. A webhook is not needed. A failed post is logged and
never affects the signup. Without a channel nothing is sent.

### Privacy

Signups hold names of real people. They never appear on the website, in logs or in the Discord
message. Rejected signups stay until the owner deletes them. Approved ones stay with the season.

### Deployment

The Box needs a second Funnel route for `/signup` on port 443. The owner enables it once, after the
release is deployed. The host and operations guides, the acceptance document and the live rules name
`/live` as the only public route and are updated, with enabling, checking and removing the new one.

The write lock of a backup import also covers `POST /signup`, which then answers like an unavailable
Box. The site preview in the admin blocks connections, so the page shows "currently unavailable"
there.

## Tests

- Unit: open and closed state around the closing time, matching of known teams, validation limits.
- Integration: the public chain admits only its two requests, foreign origins get no permission,
  closed seasons, duplicates, rate limit, logo checks with disguised and oversized files, approval
  for new and known teams, past seasons keep their look, backup round trip, H2 and MariaDB.
- Discord: pinned production requests for the member search and the channel message.
- Browser: signup page in all states on desktop and phone, approval, rejection and deletion in the admin.

## Left to the builder

Class and package names, the layout within the existing site and admin styles, wording of messages,
and the split into pull requests. A sensible order is admin and data first, then the public
endpoints, then the website page.
