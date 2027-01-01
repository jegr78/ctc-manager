# Discord team role follows the roster

Status: approved by the owner on 2027-01-01. The points marked "call" were mine and are approved with it.

## Intent

When management approves a driver for a roster, the driver should get the Discord role of the team without a second step in
Discord. When the driver leaves the roster, the role goes too. The idea came from a team chat.

Not every driver is on the Discord server, and Discord names often differ from PSN IDs. The app therefore needs a stored link
between driver and Discord account, which a person sets.

## Decided by the owner

- `/roster` and its dialog stay as they are. Only management links a driver to an account, in CTC Manager.
- Leaving the roster removes the role directly.
- A page links many drivers at once, team by team, from the members who hold the team's role.
- The app fills in an account wherever the name leads to exactly one. Nothing is stored before the admin saves.
- The bot gets the Server Members intent, because Discord gives the member list only with it.

## Goals

- Linking is optional. Without a link an approval works as today.
- The admin sees at once whether Discord changed the role.
- A Discord failure never undoes or blocks a roster decision.

## Non-goals and anti-goals

- No link by name without an admin's click. The role opens the private team channel and counts for `/picks` and `/lineup`, so a wrong match
  lets a stranger in.
- No bulk comparison of all roles with all rosters.
- The Discord account of a driver never appears on the website, in `/stats`, in racecast data or in logs.

## Approaches

1. **Role change right after the commit, in the admin's request (recommended).** One attempt with a short timeout. The page shows
   the result. No new table. A failed removal has to be finished by hand, and the message says so.
2. **Background jobs in a table with retries.** Survives an outage of Discord, but needs a table, a page for failures, backup and
   restore rules. Too much for a few changes per week.
3. **Background without a table, like the notices to the teams.** Short, but a failed removal stands only in the log, and the
   driver keeps reading the team channel unnoticed.

## The link

- `Driver.discordUserId`, optional, 17 to 20 digits, unique. It is not per season.
- **Roster requests page:** a request to add or bring back a driver without a link offers the optional field "Discord account" with
  the member search of the signup review. It is filled in if there is a suggestion, and the page says so. A linked driver shows the account.
- The link is stored in the transaction of the approval. An account that belongs to another driver refuses the approval and names
  that driver. So does choosing an existing driver who has a different account.
- **Approve selected** uses stored links only. Its result names the new drivers without an account (call).
- **Driver page:** the same field sets, changes or clears the link, also for drivers who are in a roster already. In the active
  season a new link gives the role, and changing or clearing it takes the role from the old account (call).
- **Merge:** the remaining driver takes over the link if it has none. Two different accounts refuse the merge until one is cleared (call).

## Suggestions

- Names are compared as for duplicate drivers: without team tags, separators and case, over PSN ID, nickname and earlier PSN IDs on
  one side and username, global name and server nickname on the other.
- First come members with the team's role, equal names before similar ones, then equal names on the whole server.
- There is a suggestion only if exactly one member fits. Bots and accounts linked already are left out, and two drivers never get
  the same one.
- The list is read when a page needs it and is not stored. Without the intent or without an answer the pages work without
  suggestions and say why.

## Linking many drivers

- `/admin/drivers/discord-accounts`, reached from the driver list. It opens with the first team that has drivers without an account.
- It shows the drivers in the roster of one organisation in the active season who have neither an account nor the mark "Not on Discord".
- Each has a select with the members who hold a role of that organisation, similar names first, the suggestion selected, and the
  entry "Not on Discord". Members without the role are found through the driver page.
- One click stores the team. A refused row stays with its reason and does not stop the others. Every stored link gives the role
  by the rules below, which changes nothing for a member who has it.
- "Not on Discord" is stored at the driver and ends with a link. The driver page can take it back.

## When roles change

Only the active season changes roles.

| Event | Role |
|---|---|
| Request approved: add, bring back | Give |
| Request approved: remove, with or without results this season | Remove |
| Request approved: move to another organisation | Remove the old, give the new |
| Driver page: assign, bring back, remove from season | Same rules |
| Applied lineup that registers, brings back or moves a driver | Same rules, if the driver has a link (call) |
| Merge of two drivers | The account that stays gets the role of the remaining roster place and loses that of a dropped one |
| Rename, rejection, closing, guest start | Nothing |
| Driver sheet, CSV import, restore, activating a season | Nothing (call) |

- **Given** is the effective role of the team the driver is registered for. A sub-team without a role uses that of its parent.
- **Removed** are the roles of the main team and all its sub-teams, because each can open a private channel. A role that the new
  team also uses stays.
- **Exception (call):** the role stays if the account has the Team Manager role or is listed among the people of that organisation
  in the season. Otherwise a manager who stops driving loses `/roster`, `/picks` and `/lineup`. The message says that it stayed.
- The app touches only roles stored on teams. It refuses one that is also configured as Team Manager or staff role.

## What the admin sees

- Before a removal: "Removes the role MRL from Falk", or "No Discord account linked. Check the role in Discord".
- Afterwards, as part of the success message or as a warning:

| Result | Message |
|---|---|
| Done | Falk has the role MRL / no longer has the role MRL |
| No account linked | The driver has no Discord account here. No role was changed |
| Team without a role | MRL has no Discord role. Choose it on the team page |
| Not on the server | The account is not on the server |
| Missing right or role too high | The bot may not change this role. Check "Manage Roles" and the position of its role |
| No answer, or integrations off | The role was not changed. Change it in Discord |

- The driver page has "Give team role" to repeat a failed assignment (call).
- The message to the team stays as it is and does not mention roles (call).

## Technical constraints

- `PUT` and `DELETE /guilds/{guild}/members/{user}/roles/{role}`. Both need Manage Roles, which the bot is documented to have, and a
  bot role above the team role. No privileged intent. Both can be repeated safely.
- HTTP runs after the commit and outside any SQL transaction, with the access client: 5 s timeout, rate limits are waited out, one run at a time. After an
  unanswered call the rest of a collective approval is skipped and named.
- `OutboundPolicy` and the restore lock apply. Logs name driver and team by ID and the error category.
- Before a removal the app reads the member's current roles. If that fails, it removes nothing and warns.
- V78 adds the account and the mark. Backup schema 45 carries them, older archives restore without links, and the archive check and the data audit
  use the same rule for the value.
- The Discord stand-in of the simulation learns both calls. Labels used by the video guides stay unchanged.

## Checks

- Unit tests for the rules of giving, removing, moving, exceptions and every result message.
- A test that pins the real Discord paths and error bodies (10007, 10011, 50001, 50013), and one that a failure leaves the decision stored.
- Integration tests for the unique link, the merge, backup round trip and an older archive on H2 and MariaDB.
- Both pages checked visually on desktop and mobile.
- After the deployment the owner tries one real approval and one removal, because the rights on the real server cannot be tested here.

## Delivery

One pull request. README, rule files, the Discord operations guide and the wiki follow with it. The operations guide gets the
step "move the bot role above all team roles". No command has to be registered again, and the `/roster` video stays valid.
