# Discord runbook

Operator steps for the Discord bot: the application in the Developer Portal, permissions, webhooks and IDs, errors, token rotation and backups.

The order of the whole setup, the slash commands and daily use are on the wiki page [Discord integration](https://github.com/jegr78/ctc-manager/wiki/Discord-Integration). Reports and rulings are on [Incident reporting](https://github.com/jegr78/ctc-manager/wiki/Incident-Reporting).

## Create the application

1. Open the [Discord Developer Portal](https://discord.com/developers/applications) and choose **New Application**. Use a separate application for tests, so that a test never runs with the production token.
2. Copy the **Application ID** from **General Information**. The app needs it to register the slash commands.
3. Open **Bot**, set name and avatar, and choose **Reset Token**. Discord shows the token once. Store it in a password manager.
4. Leave the three privileged intents off: Presence, Server Members and Message Content.

## Bot permissions

Open **OAuth2 → URL Generator**. Choose the scopes `bot` and `applications.commands` and the permissions below. The sum of all of them is `466809777233`.

| Permission | Needed for |
|---|---|
| View Channels, Send Messages, Embed Links, Attach Files, Read Message History | Match channels, notices, incident threads |
| Manage Channels | Create, archive and clean up match channels |
| Manage Webhooks | The webhook of each match channel, and **Create webhook** in **Discord Config** |
| Create Public Threads, Send Messages in Threads | Incident threads |
| Manage Threads | Reopen archived threads |
| Manage Roles | Give stewards access to a match channel after the reporting deadline |
| Use Application Commands, Add Reactions, Use External Emojis, Use External Stickers | Allowed for both teams in a new match channel |
| Manage Messages, Create Invite, Mention Everyone | Denied for both teams in a new match channel |

The last two rows look unusual for a bot. Discord lets a bot allow or deny only permissions that it holds itself. If one is missing, **Create Discord Channel** fails with "Discord bot is missing one or more permissions in the guild or target category." The bot mentions nobody and creates no invitations.

Do not grant **Administrator**. The bot needs no voice permissions.

Some servers give part of these permissions to @everyone. Then channel creation works without them on the bot role, until somebody changes @everyone.

### Private team channels

The permissions above do not open private channels. `/picks` and `/lineup` need the bot in every private team channel:

1. Open **Edit Channel → Permissions → Add members or roles** in the team channel.
2. Add the bot's role and choose **Done**.
3. Save the binding under **Discord Config → Private team picks**.

Repeat this for every new team. If the bot loses the access later, both commands stop working in that channel. In match channels that the app creates, the app adds the bot itself.

### Private team channels

The permissions above do not open private channels. `/picks` and `/lineup` need the bot in every private team channel:

1. Open **Edit Channel → Permissions → Add members or roles** in the team channel.
2. Add the bot's role and choose **Done**.
3. Save the binding under **Discord Config → Private team picks**.

Repeat this for every new team. If the bot loses the access later, both commands stop working in that channel. In match channels that the app creates, the app adds the bot itself.

## Invite the bot

1. Open the generated URL in a browser. You need **Manage Server** on the server.
2. Choose the server, check the permissions and choose **Authorize**.
3. On community servers, move the bot role above the roles that Discord's onboarding created.

The bot appears offline in the member list until a slash command switch is on.

## Set the token

The app reads the token only from the environment variable `DISCORD_BOT_TOKEN`, and only when it starts. Never write it into a file under version control.

| Installation | Place |
|---|---|
| Deployed server | `secrets/app.env`, then `ctc-manager stop` and `ctc-manager up`, see [deploy/README.md](../../deploy/README.md) |
| Docker Compose in the repository root | The shell, or `.env` next to the Compose file |
| Local start | `.env` for every profile or `.env.<profile>` for one, read by `scripts/app.sh start <profile>` |

The two Compose files in the repository root pass on `DISCORD_BOT_TOKEN`, but not the switches for the slash commands and incident reports. Add those to `environment` of the `app` service.

## Copy IDs

1. In Discord, open **User Settings → Advanced** and switch **Developer Mode** on. If the menu entries below are missing, restart Discord.
2. Server: right-click its icon and choose **Copy Server ID**.
3. Channel, category or role: right-click it and choose **Copy Channel ID** or **Copy Role ID**.

IDs have 17 to 20 digits. You need no webhook addresses, because the bot [creates the webhooks](#create-the-webhooks).

## Discord Config

Enter the values under **Discord Config** and save before you use the buttons.

| Field | Content |
|---|---|
| Guild ID | The server |
| Bot Application ID | The application of the bot token |
| Current Match Category ID | Category for new match channels. Without it no channel is created |
| VS Emoji Name | Name of the server emoji between two teams, `CTC` by default |
| Announcement Webhook URL | Match preview, matchday pairings and matchday schedule |
| Race-Results Forum Webhook URL and Channel ID | Race results, match day results and power rankings |
| Standings Forum Webhook URL and Channel ID | Standings |
| Info Graphics Webhook URL | Info graphics, in a text channel |
| Stewards parent channel ID, Stewards and management role IDs, Stewards forum tag IDs | Incident discussions. Channel and roles belong together, tags only for a forum |
| Signups channel ID | Notices about new team signups |
| Matchday Pairings Template | Text of the pairings message, empty for the default |

| Button | Result |
|---|---|
| Test Connection | "Connected as" and the name of the bot. Checks only the token, not the server |
| Create webhook | Creates the webhook of one field, see [Create the webhooks](#create-the-webhooks) |
| Test Announcement Webhook | Sends a test message to the announcement channel |
| Refresh Server Roles | Loads the roles for the team editor |
| Refresh Emoji Cache | Loads the emojis. Only needed right after you added or renamed one |

### Create the webhooks

Announcements, race results, standings and info graphics each need a webhook. The bot creates it for you:

1. Save the **Guild ID**, and for the two forums their channel ID.
2. For announcements and info graphics, enter the channel ID beside the button. It is used once and not saved.
3. Choose **Create webhook** below the field.

The app checks that the channel belongs to the server. Results and standings need a forum channel, the other two a text or announcement channel. The bot needs **View Channel** and **Manage Webhooks** there. No message is posted.

- If the bot already has a webhook named "CTC Manager" in the channel, the app uses it. It never touches webhooks of other people or apps and deletes none.
- Only this one webhook is stored. Other input stays on the page until you choose **Save**.
- To replace a stored webhook, tick **Replace the stored webhook** first. The old webhook stays in Discord. The app can no longer update messages sent through it.
- If somebody else changed a webhook after you loaded the page, **Save** keeps it and names it. If you edited the same field, or the channel ID or Guild ID on your page is another one, nothing is saved at first. Check the page and save again, or open **Discord Config** again.
- **Save** does not create a webhook. It keeps a typed channel ID on the page and tells you so.

You can still enter an address by hand: **Edit Channel → Integrations → Webhooks → New Webhook**, then **Copy Webhook URL**. The app accepts only webhook addresses of Discord.

### Forum threads

Race results and standings go into one forum post per season.

1. Create the two forum channels, save their channel IDs in **Discord Config** and use **Create webhook** for both.
2. Create a post for the season in each forum.
3. Edit the season. Under **Discord Integration**, choose **Link existing Thread...**, select the post and confirm.

The bot reopens an archived thread by itself. For that it needs **Manage Threads** in the forum.

### Creating an archive category

**Move to Archive** on the match page offers categories with one of these names, for the current calendar year:

```text
Match Days Archive 2027
Match Days Archive 2027 (2)
```

A category holds at most 50 channels. Create the next number when one is full, then reload the match page.

### Team signups

The bot posts the team, the season and the number of open signups to the **Signups channel ID**. It names no people. The channel needs **View Channel** and **Send Messages** for the bot, also when it is hidden from other members.

- A notice is sent once. If Discord refuses it, the log contains `The notice for team signup <id> was not sent`, and the signup stays.
- A signup entered by an admin gets no notice.
- The member search on the review page works without the Server Members intent. If it fails, enter the Discord user ID by hand.

## Error messages

| Message | What to do |
|---|---|
| "Discord authentication problem", check bot token | Check `DISCORD_BOT_TOKEN`, restart, then use **Test Connection**. After a webhook test: create the webhook again |
| "Discord bot is missing one or more permissions" | Compare the bot role with the [permission table](#bot-permissions). On community servers also check its position |
| "Channel permission audit failed" | A role could see the new channel that should not. The channel was deleted. Check the roles, then try again. If the message says that the cleanup failed, delete the channel yourself |
| "Discord connection problem", retry | Try again. If it repeats, check [Discord Status](https://discordstatus.com) |
| "Discord may have accepted this." | Look into the channel first. If the post or channel exists and the app does not know it, delete it, then try again |
| "Discord rejected the request" | Check the content, for example its length |
| "Discord resource not found" | An ID or webhook is wrong, the bot is not on the server, or a linked thread was deleted. Link a new thread in the season, then post again |
| "The bot is missing the "Manage Webhooks" permission" | Grant it to the bot role, also in the permissions of the channel or its category |
| "The bot cannot see this channel." | Check the channel ID and give the bot role **View Channel** in the channel |
| "Choose a private server text channel that the bot can currently access." | Add the bot's role to the [private team channel](#private-team-channels), and check that @everyone cannot see it |
| "Choose a private server text channel that the bot can currently access." | Add the bot's role to the [private team channel](#private-team-channels), and check that @everyone cannot see it |
| "Discord does not know this channel ID." | Copy the channel ID again. The channel may have been deleted |
| "The channel has reached Discord's limit of 15 webhooks." | Delete one under **Edit Channel → Integrations → Webhooks** |
| "The Discord server has reached its limit of 1000 webhooks." | Delete unused ones under **Server Settings → Integrations** |
| "The Discord server requires two-factor authentication for this." | The account that owns the bot application needs two-factor authentication |
| "Another "Create webhook" request is still running." | Wait a moment, then try again |
| "Discord did not confirm the new webhook." or "could not be stored" | Choose **Create webhook** again. The app uses the webhook if it exists |
| "The Discord category is full (50 channels)." | Archive match channels or choose another category |
| "The Discord server has reached its limit of 500 channels." | Delete channels. Another category does not help |

Other situations:

- **The test buttons are disabled.** Save the Guild ID or the announcement webhook first.
- **Refresh Server Roles reports "not found".** The Guild ID is wrong or the bot is not a member of the server.
- **The log shows `https://***/webhooks/***/***`.** This is intended. The log hides webhook addresses. An unmasked one is a defect, please report it.
- **The log says `Discord gateway cannot connect and will not retry`.** Discord rejected the token, or integrations are paused.
- **The log says `Ignored a Discord interaction`.** The answer would have come too late. If it repeats, check the clock of the host.

## Token rotation

Rotate the token when somebody with access leaves and at once when it may have leaked.

1. Choose **Reset Token** under **Bot** in the Developer Portal. The old token stops working immediately, so do this first after a leak.
2. Store the new token in the place named under [Set the token](#set-the-token) and restart the app.
3. Use **Test Connection**. If the new token belongs to another bot, also change the **Bot Application ID**, use **Refresh Server Roles** and register the slash commands again.
4. After a leak, look through the server for channels and messages that nobody of you created.

## Backups

A backup contains the webhook addresses of all posts and match channels, and private incident reports. Anyone who holds the file can post into your channels.

- Store backups where only the operator has access. Never send them by email or put them into a repository.
- If a backup leaked, delete the webhooks in Discord first, because **Create webhook** would use an existing one again. Then create new ones in **Discord Config** with **Replace the stored webhook**. Match channels have a webhook of their own.

All IDs belong to one server. If you restore into an installation for another server, set up **Discord Config**, the team roles, the threads and the team channels again. Matches keep their old channel. The app has no button to remove it, and **Create Discord Channel** does nothing for such a match. Clear `discord_channel_id` and `discord_channel_webhook_url` of these matches in the database, then create the channels.
