# Settings, data, and backups

- [The Settings page](#the-settings-page)
- [Look](#look)
- [AI](#ai)
- [AI apps (MCP)](#ai-apps-mcp)
- [Connections](#connections)
- [settings.json](#settingsjson)
- [Bank profiles](#bank-profiles)
- [Data and backups](#data-and-backups)
- [Environment variables](#environment-variables)

## The Settings page

Settings on the PC has a search box and these entries down its side:

| Entry | What's there |
| --- | --- |
| Look | Background, accent, text size, and a sound with reminder cards |
| Work | **Work hours**: regular hours, one-off shifts and days off, commute or **I work from home**, and hourly pay with the take-home share and days to payday its [estimates](budget.md#pay-and-can-i-afford-this) use |
| Schedule | **Regular schedule**: classes, practices, and shifts that happen every week ([more](pc.md#regular-schedule)). **Calendar links**: your calendars, each with its options, such as which one is your work calendar ([more](pc.md#calendar-links)) |
| Bedtime | **Bedtime reminders** on or off, sleep, wind-down steps, routine steps, and late-night check-ins ([more](pc.md#bedtime)) |
| Notes and recording | Where note files live, and the offer to record at the start of each class |
| AI | **AI** and **AI apps (MCP)**, both below |
| Discord | Bot token, user ID, channels, and forums ([more](discord.md#setup)) |
| Connections | Email, for noticing replies to waits, with **Disconnect** |
| Sync | This PC's name, **Pair a phone**, paired phones, and **Start over** ([more](phones.md#sync-with-the-pc)) |
| Budget | **Checking minimum and cushion**: the least you want in checking, and what the [cushion](budget.md#transfers-the-cushion-and-savings) should reach. **Bank sync with Teller**: [linking banks](budget.md#bank-sync-with-teller) |
| Feedback | Every **This didn't help**, with **Clear all** |

Ticks and switches save as soon as you click them; typed boxes keep their **Save** button. The take-home share, days to payday, checking minimum and cushion target sync with the phones, whose Settings have them too. Empty one of those boxes and save to go back to the usual number.

## Look

Pick a **background** (Black, the default, Graphite, Midnight, Light, or Sepia) and an **accent** (gray, blue, amber, teal, or mono), under Look or by typing to Ask ("use the light theme", "amber"). A change shows at once in every window, menu, and corner card. Every surface is solid, so nothing behind it shows through. The phones have the same choices, and the pick syncs between devices. The colours and rules are in [design/look.md](design/look.md).

**Text size** is Small, Normal (the default), Large, or Extra large: about 90%, 100%, 115%, and 130%. On the PC, with AI on, you can also type it to Ask: "make the text bigger", "smaller text", "extra large text". It changes at once in every window, menu, and corner card, and on the PC what's around the words grows and shrinks with them. Each device keeps its own size, so it doesn't sync. On the phones it multiplies the phone's own text size, and widgets and notifications stay the phone's size.

## AI

Waypoint works fully without AI, and AI is off on a new install. Turning it on lets Waypoint sort what you type in your own words, write notes from files and recordings, and write practice questions. Under **Settings**, **AI**, tick **Use AI** and pick a provider:

| Provider | Cost and data |
| --- | --- |
| **Your Claude plan (Claude Code)** | Install [Claude Code](https://code.claude.com), sign in (**Open a terminal to sign in**), and press **Test it**. Counts toward your plan's usage limits with no extra bill. For your own use with your own plan. |
| **Anthropic API key** | Create a key in the Claude Console, add a little credit, paste it, and press **Test it**. You pay per use, typically a few cents a month. |
| **Another provider or a model on this PC** | OpenAI, Google Gemini, OpenRouter, Ollama, LM Studio, or any OpenAI-compatible address. Cloud providers bill you at their prices and their terms apply. Ollama and LM Studio run on this PC: nothing leaves it and it's free, but it needs a capable PC and a context length of at least 16,000 tokens. |

**Test it** makes a tiny call, then has the made-up message "buy oat milk" sorted the way Ask does, so a model that can't do that is caught here. None of your own data is in it.

Keys are kept encrypted to your Windows user. You can pick one model for quick jobs (sorting, nudges, smaller steps) and one for writing (notes, practice questions).

**Use AI for** has a tick for each feature, and says what each one sends: Ask and Discord, money by text, Break down and Make it smaller, notes from files and recordings, practice questions, and assignment nudges. A deadline the AI hasn't planned yet still gets its reminder at 7 PM the evening before. Anything not ticked works as if AI were off: [Ask reads what you type on its own](pc.md#ask), [Break down](pc.md#rows) lets you type the steps, and [notes](pc.md#notes-from-files) are the file's own text. With Ask and Discord unticked, Break down, Make it smaller, and "I can't start" send only the item and what you're working on. Budget numbers are a separate tick, off to begin with: without it, only your category names and what you bought in the last day, as you typed it, are sent, with no amounts. Balances, accounts, safe to spend, and bank purchases stay on the PC, and so does anything said about money earlier in the chat. Waypoint answers "can I afford $65?" and "what's my balance?" itself then. Without money by text, nothing about money is sent. Files and audio never leave the PC, only their text. **This month** shows how many tokens were sent.

`WAYPOINT_CLAUDE_PATH` names the `claude` program if it isn't found on PATH.

## AI apps (MCP)

AI apps on this PC, such as Claude Desktop or Claude Code, can use Waypoint's tools to read your To do, notes, lists, and budget. `install.ps1` puts `waypoint-mcp.exe` beside `Waypoint.exe` for them. Under **Settings, AI apps (MCP)**:

- **Let AI apps use Waypoint** turns the tools on.
- **Let them make changes** allows adding, checking off, and moving items, and adding to lists. Every change shows in History under AI apps, where it can be undone while it still stands. An item you've changed since an AI app added it isn't deleted by undoing the add.
- **Share budget numbers** allows safe to spend, spending, bills, and balances.
- **Add to Claude Desktop** writes Waypoint's entry into Claude Desktop's settings (keeping a `.bak` copy). For other apps, copy the MCP settings shown, or the one-line command for Claude Code.

Nothing is ever deleted, and money can only be read. Waypoint has to be open for the tools to work, and sends nothing on its own. A date more than 100 years from today is refused, and one in another year, or already gone, is said back with its year and today's date, so an AI app that has the year wrong can tell.

## Connections

**Email app ID** connects a personal Outlook mailbox (Outlook.com, Hotmail, or Live), read only to notice a reply from someone you're [waiting on](pc.md#waiting-on-someone). A work or school mailbox can't be connected. Money is never read from email.

The app ID is the Application (client) ID of an app you register for Waypoint yourself with Microsoft. [Microsoft's steps](https://learn.microsoft.com/en-us/entra/identity-platform/quickstart-register-app) say what account that takes. Two settings have to differ from what Microsoft suggests:

1. In the [Microsoft Entra admin center](https://entra.microsoft.com), open **App registrations** and choose **New registration**. Any name will do.
2. Under **Supported account types**, choose **Personal accounts only**. The single tenant choice Microsoft recommends can't sign in to a personal mailbox.
3. Leave the redirect address empty and choose **Register**.
4. Open **Authentication**, and under **Advanced settings** set **Allow public client flows** to **Yes**, then save. Waypoint signs in with a code you enter on Microsoft's page, and Microsoft only allows that with this on.
5. Copy the **Application (client) ID** from **Overview** into **Email app ID** and choose **Save**.

Then choose **Connect email** in the tray menu. A Microsoft page opens: enter the code Waypoint shows, sign in to the mailbox, and agree to Waypoint reading mail. If Microsoft turns the app down, Waypoint says which of these settings to change. If the internet drops for a moment, it keeps trying until the code runs out.

New mail is read every five minutes. A big backlog is read up to 1,000 messages at a time, so it can take a few checks.

**Disconnect**, beside Email in the list, takes the saved sign-in off this PC, with how far the mailbox was read. Replies already noticed stay on your list. To take away Waypoint's permission as well, remove it from the apps in your Microsoft account. Restoring a backup leaves the sign-in as it is.

## settings.json

A few rarer options live in `%LOCALAPPDATA%\Waypoint\settings.json`. Restart Waypoint after editing it. Comments and trailing commas are fine. If the file can't be read, Waypoint starts without it, leaves it as it is, and says in Ask which line to fix. Classes and bedtime in the file are taken in once it can be read again. What's saved on the Settings page is used over the file.

```json
{
  "briefingTime": "07:30",
  "weeklyResetTime": "18:00",
  "workCommuteMinutes": 15,
  "bedtime": {
    "sleepHours": 8,
    "readyMinutes": 45,
    "eveningStepName": "Evening step",
    "eveningStepMinutes": 75,
    "windDownStepName": "Wind-down step",
    "windDownStepMinutes": 30,
    "latestBedtime": "01:00",
    "headsUpMinutes": 90,
    "saveSpotMinutes": 60,
    "routineMinutes": 45,
    "wrapUpMinutes": 15,
    "bedMinutes": 0,
    "snoozeMinutes": 15,
    "quietAfterWrapUp": false,
    "lateCheckIns": false,
    "routineSteps": []
  },
  "discord": {
    "ownerUserId": "your user id",
    "captureChannelId": "...",
    "alertsChannelId": "...",
    "budgetChannelId": "...",
    "toDoChannelId": "optional",
    "listsChannelId": "optional",
    "notesChannelId": "optional",
    "historyChannelId": "optional",
    "notesForumChannelId": "optional",
    "listsForumChannelId": "optional"
  },
  "outlook": { "clientId": "your Azure app's client ID" }
}
```

The values shown are the defaults, except `latestBedtime`, which is unset unless you give one.

- **Bedtime**: each `Minutes` value counts back from bedtime, and `null` turns that reminder off (for the two wind-down steps too). With all seven `null`, **Bedtime reminders** is off until you turn it on in Settings, and a paired phone's goes off too. Once that switch has been used, or sync has sent it, it wins over the file. Turning it on over a file like that brings back the usual times. `routineSteps` adds your own checklist steps. `quietAfterWrapUp` holds purchase alerts, assignment nudges, and briefings until morning after the wrap-up; class alerts, exams, and reminders you asked for still come through.
- **Discord's bot token** doesn't go here. Paste it under **Settings, Discord**, which keeps it encrypted to your Windows user. If your file has a `botToken` line from before, Waypoint saves it encrypted the first time it reads it, unless one is already saved in Settings, and says once in Ask that you can delete the line. It never edits the file.
- **Older keys**: `calendarFeedUrl` and `schedule` (classes with `termStart`, `termEnd`, `noClassDates`, and `meetings`) are taken in once, as a calendar link and as Regular schedule entries. After that, change them in Settings.

## Bank profiles

The CSV importers and bank sync know one bank for each of five parts: checking, a card whose exports have no type column, a card whose exports have one, a brokerage, and a payment app. Built in, these are made-up examples: Northwind Bank, Contoso Card, Lucerne Card, and Tailspin Pay, with the brokerage called "your brokerage" until you name it.

To map them to your own banks, copy [`bank-profiles.example.json`](../bank-profiles.example.json) to `bank-profiles.json` next to `settings.json` and set each one's account name, CSV headers, and statement wording. The example file explains every key. The main ones:

| Key | Says |
| --- | --- |
| `purchasePrefix`, `referenceSuffix` | How checking purchases start and end in the checking export (regular expressions) |
| `savingsDescriptors` | How a transfer to savings reads in the checking export |
| `paymentDescriptors`, `creditDescriptors` | How paying a card reads in checking, and a card's rewards credits |
| `exportPaymentDescriptors`, `csvDateHeaders` | How a card's own export shows payments and the purchase date |
| `typeColumn` | The rewards card export's DEBIT or CREDIT column |
| `checkingDescriptors` | How money to the brokerage, or from the payment app, reads in checking |
| `csvColumns`, `csvDoneStatuses` | The payment app's own export |
| `merchantNames` | Readable merchant names, as pairs of statement text and the name to show |

It's read at startup, and anything left out keeps its built-in value. If it can't be read, Waypoint starts without it, leaves the file as it is, and says in Ask what to fix. Bank files and bank sync wait until then, so nothing goes under the wrong account. Keys older copies used for alert emails are ignored. The names are the account names purchases are kept under, so keep them the same as your accounts in Waypoint.

With sync on, the file is read again whenever it changes and its text goes to the phones, so their Budget names accounts and reads bank files the same way. The PC's file stays the one to edit: nothing from a phone is written to it. `bank-profiles.json` is in `.gitignore`.

Backups hold the copy the phones use and not the file. On a new PC set up from a backup, or one whose file was lost with the data folder, the phones keep their profiles, and **Settings, Phone sync** says the PC has no `bank-profiles.json` with a **Put the file back** button. It makes the file from the copy and never writes over one that's there. Deleting the file on the PC that had it still takes the profiles off the phones.

## Data and backups

Everything lives in `%LOCALAPPDATA%\Waypoint`. Waypoint backs up the database once a day into its `backups` folder and keeps 14 days. Each copy is checked before it's kept, and if backups stop working for a few days, or the data turns out to be damaged, Ask says so. **Back up now**, **Restore a backup...**, and **Export notes...** are in the tray menu. A restore saves the current data first as a `-before-restore` copy, so a wrong pick can be undone. With a phone paired, what the backup holds is put back on the phones too, and nothing is deleted from them: anything added since the backup comes back to the PC at the next sync. Those copies all stay for 14 days, however many backups you look through, and the newest three stay longer. A backup that can't be used changes nothing. Feedback notes are in the database, so backups keep them, and Export notes also writes them to `Feedback.txt`.

**If Waypoint can't open your data** at start, a window says why. When the file is damaged, it finds the newest good backup and **Put this backup back** uses it. The damaged file is never deleted: it's renamed to `waypoint-unreadable-` and the date, in the same folder. With a phone paired, newer changes on the phone come back at the next sync, though things made on the PC after that backup stay only on the phone until they're edited there.

To do it by hand, close Waypoint, move `waypoint.db`, `waypoint.db-wal`, and `waypoint.db-shm` out of the data folder, copy a file from `backups` in, and rename it to `waypoint.db`. With a phone paired, use the window instead, since it gets sync ready for the older copy too.

**Older and newer versions.** The database carries the version of its tables, and so does every backup. What a newer Waypoint adds, an older one leaves alone, so going back a version with `install.ps1 -Rollback` keeps working, and a backup made by a newer version restores into an older one with what was added still in it. Only a change an older version can't open is marked as one. An older Waypoint then doesn't open that data: the window at start says "Your data was last used by a newer version of Waypoint, and this version can't open it. Install the newer version again, or put back a backup from before it." and changes nothing. Restoring such a backup says "That backup is from a newer Waypoint. Update Waypoint, then restore it. Nothing was changed."

With a phone paired, the same goes for what a phone on a newer version sends. The PC keeps what it doesn't know yet, passes it on to the other phones, and shows it once the PC is updated too. Until then, something only the newer version knows, such as a new kind of item, isn't in the PC's lists.

Problems are shown in plain words, with the details in `errors.log` in the data folder.

The phones keep their own backups: see [phones.md](phones.md#backups).

## Environment variables

| Variable | Does |
| --- | --- |
| `WAYPOINT_DATA_DIR` | Use a different data folder. A copy with its own folder runs beside the installed one. Set for your Windows user, it's the installed copy's folder too, and `install.ps1` keeps to it. |
| `WAYPOINT_TRIAL=1` | With its own data folder, a rehearsal: notes stay in that folder, the start-with-Windows entry is left alone, and no reminders, alerts, Discord, email, calendar, bank sync, or record offers start. |
| `WAYPOINT_TRIAL_ALERTS=1` | In a trial run, turns reminders and alerts back on, and nothing else |
| `WAYPOINT_REDUCE_MOTION=1` | Turns off Waypoint's animations, as Windows' Animation effects being off does |
| `WAYPOINT_CLAUDE_PATH` | Where the `claude` program is, if it isn't on PATH |

Variables used only by tests are in [development.md](development.md#environment-variables-for-tests).
