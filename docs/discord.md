# Discord

A private Discord server gives you Waypoint's alerts, capture, and slash commands on any phone. With it set up, every alert goes there alone. If Discord can't be reached after about 5 minutes of retries, the alert shows on the PC instead. Alerts are sent from the PC, so it has to be on.

If a phone is paired and you're at the PC when a reminder comes due, it shows on the PC and an Android phone stays quiet (an iPhone still shows it); **Also send reminders to Discord** under Settings, Sync sends them there too. With no phone paired, they always go to Discord.

- [Setup](#setup)
- [Capture channel](#capture-channel)
- [Slash commands](#slash-commands)
- [Pinned views](#pinned-views)
- [Notes and lists forums](#notes-and-lists-forums)

## Setup

1. Create a private server with channels for capture, alerts, and budget. To-do, lists, notes, and history channels are optional, for [pinned views](#pinned-views). For notes and lists on the phone, also make two **Forum** channels.
2. At the [Discord Developer Portal](https://discord.com/developers/applications), create an application, add a bot, turn on **Message Content Intent**, and copy its token.
3. Under **OAuth2 > URL Generator**, pick the `bot` and `applications.commands` scopes, then the View Channels, Read Message History, Send Messages, Embed Links, Add Reactions, and Pin Messages permissions (Manage Messages covers Pin Messages where it isn't listed). For the forums, also pick **Send Messages in Threads**, **Manage Threads**, **Manage Messages**, and **Manage Channels**. Open the link to invite the bot. A bot invited before needs the new link once.
4. Turn on Developer Mode in Discord, then right-click to copy your user ID and each channel ID.
5. Enter them under **Discord** in Settings (the two forum IDs go in the optional **Forum channel IDs** boxes), choose **Save**, then **Send test message**.

Keep the token private. A token typed in Settings is kept encrypted to your Windows user, so don't put it in `settings.json`. Only your user ID is listened to.

## Capture channel

Anything you type there arrives right away while the PC is on, and gets its answer as a reply. "What do I do now?" works too. [Without AI](pc.md#ask) the same plain rules as Ask apply, and most questions show what Find has. "Can I spend $40?" is answered either way. Messages sent while the PC was off are picked up when it's back. Pictures, PDFs, Office files, and text files up to 10 MB are read like a [dropped file](pc.md#dropping-files), and a bank CSV goes through the import.

A voice message, or an audio file up to 5 minutes, is turned into text on the PC with the same Whisper used for lectures, then taken exactly as if you'd typed it. The reply shows what was heard. Until speech to text is set up (the first **Import audio...** on Notes asks), the voice note is kept and read later, and the reply says so once. The audio is deleted once its words are saved. Anything longer is a recording: add it on the Notes page.

On alerts, reacting ✅ or ⏰, or replying `done` or `snooze`, works like the buttons. Only your own reactions and replies count. A handled alert turns gray. A reminder set to keep reminding stays on its own rhythm after Not now, and the reply says when it next comes. `/snooze` with minutes moves it.

## Slash commands

These answer straight away, without AI. `/help` lists them.

| Command | Does |
| --- | --- |
| `/now` | The next thing to do, with a Start button |
| `/today`, `/todo` | Today, or the week |
| `/budget`, `/afford` | Budget, and whether you can afford something |
| `/lists`, `/waiting` | Your lists, and what you're waiting on |
| `/add` | Add an item with a title and an optional date, time, and kind. A time with no kind makes a reminder. |
| `/new` | A form to add a task, deadline, reminder, event, or exam, like **+** on To do |
| `/done`, `/move`, `/start` | Suggest items as you type. `/move` can change only the time. `/start` alone starts on the most pressing thing. |
| `/took` | Marks a dose taken, once for its day |
| `/spent` | Add a purchase |
| `/check`, `/listadd` | Check off or add to a list (`/listadd` takes several, with commas) |
| `/notes` | Your note folders, one folder, or a search of your notes |
| `/history` | What was finished, canceled, reopened, or went past, with filters, search, and a menu to reopen one |
| `/search` | Find anywhere: To do, lists, notes, History, and purchases |
| `/purchases` | This month's purchases, newest first, with the month before a press away |
| `/settings` | Work hours, bedtime, theme, and how each connection is doing, with forms for bedtime and work hours. Tokens and links are never shown. |
| `/order` | Move To do filters, lists, or note folders up or down |
| `/snooze`, `/save-spot` | Snooze, or save your spot (a short form when nothing's typed) |
| `/pinhere`, `/unpin` | Keep a pinned view in this channel, or stop |

Dates can be typed as today, tomorrow, friday, next monday, in 3 days, 11/14, Nov 14, or 2026-11-14, and times as 3pm, 3:30 pm, or 15:30.

## Pinned views

Pinned views keep To do for the week, Waiting on, Budget, each list, the notes folder index, and History in one message each, edited in place without notifying your phone. `toDoChannelId`, `listsChannelId`, `notesChannelId`, and `historyChannelId` in [settings.json](settings.md#settingsjson) place them, or use `/pinhere`. They update within about a minute, or right away after a change from Discord. A view too long for one message shows a page at a time with Back and Next.

- **To do** has a menu to mark things done, and each **list** has one to check things off.
- **Notes** lists every folder with its count, with **Search notes** and **New note**. Pick a folder, then a note, to read it a page at a time; what you open comes as a reply only you see. A file sent in the notes channel becomes a note, the same as dropping it on the Notes page. Files are only seen while Waypoint is connected.
- **History** has **All**, **Completed**, **Canceled**, **Reopened**, and **Past**, **Search**, and a **Reopen one** menu.

## Notes and lists forums

Notes and lists can each live in a Discord forum channel, one post per note or list, which reads well on a phone. Set them under **Discord** in Settings, or as `notesForumChannelId` and `listsForumChannelId`.

**Notes forum**

- Every note gets a post named after it, tagged with its folder ("Parent / Child" when that fits in 20 characters). A forum holds at most 20 tags, so past 20 folders the rest go untagged, and Settings says so.
- The note's text is in Waypoint's own messages, split when it's long, with checkboxes as ☐ and ☑ and tables written as lines. Sources and transcripts stay on the PC and show only as a line such as "Sources: 2 files, kept on the PC".
- **Typing in a note's post** adds a paragraph at the end of the note, as if typed on the PC; your message is taken away once saved. A file sent there joins the note's sources.
- **Edit** under each part opens that part's Markdown in a form. If the part changed since the form opened, your changed lines go at the end of the note under a "From Discord" line instead, and the reply says so.
- **A new post** becomes a note: its name is the title, its first tag picks the folder, and its first message is the text. Files in it become the note's sources.

**Lists forum**

- Every list gets a post, Shopping first, with a menu to check things off (25 at a time) and Start over once something is checked.
- Typing in a list's post adds each line, or each part between commas, as an entry (a comma inside a number, as in 1,000 piece, keeps it whole). A new post makes a new list from its first message's lines; one named like an existing list adds to that list.

**Both**

- Changes on the PC show in the posts within about a minute. A new title waits until it has stayed the same for about two minutes, since each rename leaves a line in the post.
- A post deleted on Discord is made again; the note or list is never touched. Deleting a note or list on the PC deletes its post, unless something typed there hasn't been read yet, in which case the post is archived with a message so nothing is lost.
- Without Manage Messages, saved messages get a ✅ instead of being taken away. Without Manage Channels, folders get no tags. Without Manage Threads, Waypoint can't rename or delete posts you started.
- Messages typed while Waypoint was off are read within a few minutes once it's back. Anything Discord can't hand over right then is left in place and tried again.
