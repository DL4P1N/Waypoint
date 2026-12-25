# Waypoint

A personal planner for Windows, with Android and iPhone apps. It keeps your to-dos, deadlines, classes and shifts, bedtime, notes, lists, and budget in a local database on each device, and the phones sync straight with the PC over your Wi-Fi. AI is optional: turn it on and Waypoint sorts whatever you type, in your own words, into the right place.

All screenshots use made-up data, and are retaken whenever the UI changes ([how](docs/development.md#screenshots)).

**PC**

| Home | To do |
| --- | --- |
| <img src="docs/images/pc-home.png" width="400" alt="Home on the PC"> | <img src="docs/images/pc-todo.png" width="400" alt="To do on the PC"> |
| **Week view** | **Budget** |
| <img src="docs/images/pc-week.png" width="400" alt="Week view on the PC"> | <img src="docs/images/pc-budget.png" width="400" alt="Budget on the PC"> |
| **Home on the Light background** | **Home on the Sepia background** |
| <img src="docs/images/pc-home-light.png" width="400" alt="Home on the PC with the Light background"> | <img src="docs/images/pc-home-sepia.png" width="400" alt="Home on the PC with the Sepia background"> |

**Android**

| Home | To do | Week | Budget |
| --- | --- | --- | --- |
| <img src="docs/images/android-home.png" width="200" alt="Home"> | <img src="docs/images/android-todo.png" width="200" alt="To do"> | <img src="docs/images/android-week.png" width="200" alt="Week"> | <img src="docs/images/android-budget.png" width="200" alt="Budget"> |
| **Light background** | **Sepia background** | **Sliding along the bar** | |
| <img src="docs/images/android-home-light.png" width="200" alt="Home on the Light background"> | <img src="docs/images/android-home-sepia.png" width="200" alt="Home on the Sepia background"> | <img src="docs/images/android-bar-mid-drag.png" width="200" alt="A finger sliding along the bottom bar, with the page's name showing"> | |

**iPhone**

| Home | To do | Week | Budget |
| --- | --- | --- | --- |
| <img src="docs/images/iphone-home.png" width="200" alt="Home"> | <img src="docs/images/iphone-todo.png" width="200" alt="To do"> | <img src="docs/images/iphone-week.png" width="200" alt="Week"> | <img src="docs/images/iphone-budget.png" width="200" alt="Budget"> |
| **Light background** | **Sepia background** | | |
| <img src="docs/images/iphone-home-light.png" width="200" alt="Home on the Light background"> | <img src="docs/images/iphone-home-sepia.png" width="200" alt="Home on the Sepia background"> | | |

## What it does

- **Ask**: type anything and it becomes a task, deadline, list item, expense, or note; it also answers and changes things. [More](docs/pc.md#ask)
- **To do**: reminders, a "what do I do now?" suggestion, help getting started, and a week of time blocks. [More](docs/pc.md#to-do)
- **Waiting on**: tracks replies you're waiting for and nudges you once on the follow-up day. [More](docs/pc.md#waiting-on-someone)
- **Medicine**: dose reminders with Took it, and "did I take my meds?". [More](docs/pc.md#medicine-reminders)
- **Notes and lists**: a formatted editor over plain Markdown files, lists you can run again, and Find anywhere. [More](docs/pc.md#notes-lists-and-find)
- **Lecture recording**: transcribed on the PC with Whisper, then written up as a note. [More](docs/pc.md#lecture-recording)
- **Classes, work, and calendars**: a regular schedule, calendar links, and Time to leave alerts. [More](docs/pc.md#classes-work-and-bedtime)
- **Bedtime**: gentle reminders before early mornings, and nothing is ever locked. [More](docs/pc.md#bedtime)
- **Budget**: budgets, pay forecasts, "can I afford this?", a wait list, CSV import, and bank sync with Teller. [More](docs/budget.md)
- **Discord**: alerts, capture, voice notes, and slash commands on any phone. [More](docs/discord.md)
- **AI, optional**: your Claude plan, an API key, or a model on your own PC, with a tick for each feature. [More](docs/settings.md#ai)
- **AI apps**: Claude Desktop and other MCP apps can read and add to Waypoint, if you let them. [More](docs/settings.md#ai-apps-mcp)
- **Phone apps**: every page on Android and iPhone, with notifications, a widget, and backups. [More](docs/phones.md)
- **Five backgrounds and five accents**, the same on every device, and four text sizes, each device with its own. [More](docs/settings.md#look)

## Install

### PC

1. Install the [.NET 10 SDK](https://dotnet.microsoft.com/download/dotnet/10.0). On a PC with an Arm processor, also install the x64 .NET 10 Desktop Runtime from the same page.
2. From the repo folder, run:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\install.ps1
   ```

   It runs the tests, builds Waypoint into `%LOCALAPPDATA%\Programs\Waypoint`, adds a Start Menu shortcut, and starts it. Run it again to update; `-Rollback` goes back to the previous version.
3. Optionally, turn on AI under **Settings, AI**.

Details: [installing and updating](docs/pc.md#installing-and-updating).

### Android

There's no store listing yet. Install [Android Studio](https://developer.android.com/studio), then build the app from `android/` and install it with the phone plugged in. The steps and the command are in [installing on Android](docs/phones.md#installing-on-android).

### iPhone

Signed in to GitHub, download **Waypoint-ipa** from the latest **iOS** workflow run under this repo's **Actions** tab, and install it with [SideStore](https://sidestore.io) and a free Apple ID. No Mac needed; the iPhone needs iOS 16 or newer. If the download has expired, [installing on iPhone](docs/phones.md#installing-on-iphone) says how to build your own.

## Sync and privacy

Waypoint keeps your data in a local database on each device. There's no account and no Waypoint server. Phones pair with the PC by QR code and then sync straight with it over your Wi-Fi, encrypted, trusting only that PC. Waypoint itself sends things only where you set it up: your AI provider if you turn AI on, your own Discord server, and your bank through your own Teller account. [More on sync](docs/phones.md#sync-with-the-pc)

Three things outside Waypoint's own code can send its data, or data about the app, off a device:

- **Your phone's own backup.** Google's backup on Android and iCloud Backup on the iPhone include Waypoint's database. [What goes, and how to turn it off](docs/phones.md#google-and-apple-backups)
- **OneDrive on the PC.** Notes are also saved as files in `Documents\Waypoint Notes`, and where OneDrive backs up Documents, they're uploaded with it. [Notes](docs/pc.md#notes) says how to move the folder.
- **Google's QR scanner on Android**, used when pairing, reports diagnostics and usage to Google. Google's list of what it collects has nothing from your lists, notes, or money. Typing the code instead doesn't use it. [More](docs/phones.md#sync-with-the-pc)

## Docs

- [On the PC](docs/pc.md): installing, Ask, To do, notes and lists, classes, work, and bedtime
- [Budget](docs/budget.md): budgets, pay, imports, bank sync, and savings
- [Discord](docs/discord.md): setup, capture, slash commands, pinned views, and forums
- [Settings, data, and backups](docs/settings.md): the Settings page, AI, settings.json, bank profiles, and environment variables
- [On your phone](docs/phones.md): installing, pages, notifications, sync, and backups on Android and iPhone
- [Development](docs/development.md): project layout, building, tests, CI, and screenshots

## Contributing

[Development](docs/development.md) covers building and testing each app. Two rules for every change:

- A change to the UI refreshes the affected screenshots in `docs/images` in the same change.
- Test data, screenshots, and examples use made-up names only. Real bank wording belongs in your own gitignored `bank-profiles.json`.
