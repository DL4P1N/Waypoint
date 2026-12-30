# Waypoint on the PC

Waypoint for Windows sits in the system tray. Left-click the tray icon, or choose **Open Waypoint**, to open the window on Home.

- [Installing and updating](#installing-and-updating)
- [Getting around](#getting-around)
- [Ask](#ask)
- [To do](#to-do)
- [Notes, lists, and Find](#notes-lists-and-find)
- [Classes, work, and bedtime](#classes-work-and-bedtime)

Budget has its own page: [budget.md](budget.md). Discord is in [discord.md](discord.md), and every setting in [settings.md](settings.md).

## Installing and updating

You need Windows 10 (version 2004 or newer) or Windows 11, the code (on GitHub, **Code** then **Download ZIP**, or clone it with git), and the .NET 10 SDK, which includes the .NET 10 Desktop Runtime the app runs on. On a PC with an Arm processor, such as a Snapdragon laptop, also install the **x64** .NET 10 Desktop Runtime from the same [download page](https://dotnet.microsoft.com/download/dotnet/10.0), since Waypoint is an x64 app. The installer stops and names what's missing. Then run this in PowerShell, in the repo folder:

```powershell
powershell -ExecutionPolicy Bypass -File .\install.ps1
```

The installer:

1. builds `Waypoint.exe` and `waypoint-mcp.exe` into `%LOCALAPPDATA%\Programs\Waypoint`;
2. adds a Start Menu shortcut, starts the app, and the first time opens its window and sets it to run at sign-in (later installs leave that as you set it).

If that folder already holds something that isn't Waypoint, it stops and changes nothing. If you've changed the code, `-RunTests` runs the Core tests first, which can take half an hour, and installs nothing if any fail.

To update, get the newest code and run it again. To try code changes without installing, use `dotnet run --project src/Waypoint.App`. That copy opens your real data, so exit the installed Waypoint from its tray icon first; to try it on a folder of its own instead, see [environment variables](settings.md#environment-variables). Either way **Start with Windows** keeps pointing at the installed copy.

An update leaves your data alone, even if you keep it inside the install folder: it only removes files that an earlier version put there. It stops, changing nothing, if your data folder is the install folder, holds it, or is inside its `versions` folder.

An update can't leave a half-copied install behind:

- Each build is copied whole into `versions\<time>-<commit>` and checked byte for byte before anything is stopped.
- The running app is asked to close the usual way, so drafts are saved and a recording finishes. It gets up to 2 minutes (`-CloseLimitSeconds`) once it says it's closing; if it's still saving then, the install stops with nothing switched. It's only stopped by force if it never answers within 20 seconds. If another copy is open from somewhere else on the same data, such as one from `dotnet run`, the install stops with nothing switched and asks you to close it.
- The new `Waypoint.exe` is switched in by rename, keeping the old one as `Waypoint.previous.exe`. If anything fails partway, the old files are put back and the old version is started again.
- If the new version isn't still running after 8 seconds (`-StartCheckSeconds`), the previous one is put back and started.
- The current version and the one before it are kept. An older version opens data a newer one has added to. If the newer one changed it in a way the older can't open, the older one says so in a window at start and changes nothing ([Data and backups](settings.md#data-and-backups)). To go back to the other one:

  ```powershell
  powershell -ExecutionPolicy Bypass -File .\install.ps1 -Rollback
  ```

To try the installer itself, give it a folder of its own with `-InstallRoot <folder>` (new, empty, or one it installed into before). It then leaves the shortcut and sign-in entry alone and starts that copy as a trial run on its own data folder (`-DataDir`, or `data` inside the install folder), so it never opens your data. `-RunKey <registry key>` keeps that trial's sign-in entry in a key of its own, and `-PublishedFolder <folder>` installs an already-built folder instead of building.

A fresh copy shows a **Getting set up** card on To do: add a first task, add work hours, say how you're paid, and pair a phone. Each line opens the right place and goes away once done or once you've opened it; the phone line also goes once a phone is [paired](phones.md#sync-with-the-pc), and opens Settings at **Sync**. **Hide this** puts the card away for good.

### Uninstalling

```powershell
powershell -ExecutionPolicy Bypass -File .\uninstall.ps1
```

It asks a running Waypoint to close the usual way, then removes what the installer put there: the program files in `%LOCALAPPDATA%\Programs\Waypoint` and its `versions`, the Start Menu shortcut, and the **Start with Windows** entry. Anything else you keep in that folder stays. A shortcut or sign-in entry that starts a copy somewhere else stays too, and if the folder doesn't look like a Waypoint install, nothing is changed. If something has a file open, such as an AI app using `waypoint-mcp.exe`, it says which; close it and run the script again. If you used **Add to Claude Desktop**, take Waypoint's entry out of Claude Desktop's settings yourself, since the installer didn't add it.

Your data is never removed, even when it's inside the install folder. It's in `%LOCALAPPDATA%\Waypoint`, or the folder you set as `WAYPOINT_DATA_DIR`, and the script says where. To delete it for good, delete that folder yourself. Without it, installing again starts fresh.

## Getting around

The side list has **Home**, **To do**, **Notes**, **Budget**, **History**, and **Settings**, then **Find**. Home opens first, with a greeting, Up next, Waiting on, Tonight (on nights before an early start), the latest note, Money, and Shopping. Each page has a column with search and a **+** button for adding things without Ask.

| Shortcut | Does |
| --- | --- |
| Ctrl+1 to Ctrl+6 | Switch page: Home, To do, Notes, Budget, History, Settings |
| Ctrl+F | Search this page. On Home it opens Find. |
| Ctrl+N | Add the page's usual kind: a task on To do (a wait while **Waiting on** is open), an expense on Budget, a note on Notes |
| Ctrl+K | Find anywhere (in a note, Ctrl+K is the link box) |
| Ctrl+E | Show a note's Markdown, or the formatted note again |
| Ctrl+Alt+Space | Open Ask from anywhere. If another app has those keys, Ask opens from the tray menu. |
| Ctrl+Alt+M | Mark a moment while recording |
| Ctrl+Alt+R | Bring the newest [reminder card](#reminder-cards), the small window in the corner of the screen, forward. Esc on a card gives the gentlest answer (Not now, 10 more minutes, Still waiting) or closes it. |

Animations are short and calm, and follow Windows' Animation effects setting.

## Ask

Type whatever is on your mind into the Ask box on the right of the window, or choose **Ask Waypoint...** in the tray, and press Enter. Ask stays open on every page, and its example prompts can be clicked to fill the box. On a screen with no room for it beside the page, such as a small one at 150% scale, it starts put to the side, and the strip at the right edge opens it. If it can't be saved, say because another program is holding the data, your words come back to the box with a line saying so.

Captures are saved before they're sorted, so nothing is lost offline. With [AI](settings.md#ai) on, Ask understands your own words, and anything it couldn't sort is saved and tried again on its own: after a minute, then at growing waits up to an hour (every 5 minutes while there's no connection), and right away when you type something else, restart Waypoint, or change the AI settings. The line above the box says why it's waiting, such as no credit left. A clear reminder, such as "remind me at 9pm to call the bank" or "dentist friday 3pm", doesn't wait: if AI can't be used, it's set right away without it, so it still rings, and the reply says to check it. A message that may ask for more than one thing, such as "remind me to call mom at 5pm and add milk to the shopping list", waits, so no part of it is lost. A message that itself can't be sorted after a few tries is read without AI if it has a day in it, with all your words kept on the item, or else kept as a note, and the reply says so. Without AI, Waypoint reads what you type on its own, straight away:

| Type | Without AI |
| --- | --- |
| "dentist tomorrow at 3", "paper due friday", "water the plants every day at 9" | Adds one item with its date, time, or repeat. A time range such as "2-3pm" is set for its start. "The rent isn't due friday" is kept as typed, with no deadline. |
| "take out the trash at 7pm, and the essay is due friday" | Adds one item for each when every one says its own day or time. "Meds at 8am and 8pm" is two reminders, and so is "stretch at noon and midnight tomorrow", both on that day. When Waypoint can't tell them apart, it adds one item with the first thing's own day and time, keeps the whole message on it, and says it may be more than one thing. |
| "$12 lunch", "12.50 gas", "spent 12 on lunch" | Adds a purchase with no category |
| "buy milk", "note: the wifi name" | Adds it to Shopping, or to Notes |
| "add milk to shopping", "add socks, charger to packing" | Puts them on Shopping or a list you already have, with **Undo** under the reply. Commas separate several things. |
| "I want headphones for $80" | Puts it on Budget's [wait list](budget.md#wait-list), with **Undo** under the reply. It has to be written that way, with a $. |
| "done paper", "I finished the paper" | Checks the item off when exactly one open item's title has those words. History can undo it. |
| "when is the recital?" | Shows up to five matches from **Find** |
| "can I afford $65?", "what's my balance?" | Answers from your [budget](budget.md) |

Anything else is added as a new item, so nothing typed is lost. A date that can't be, such as 13/45, a day it can't work out ("lunch next week at noon"), or a repeat it can't hold (several days, or the first Monday of each month) is kept as typed, and the reply says how to write it. Messages an earlier version left waiting are read when Waypoint starts, as of the day they were written, with one reply for all of them.

"break down Paper #2" opens a box to [type the steps yourself](#rows).

Most of these need AI:

| Want to | Type |
| --- | --- |
| Change something | "move the midterm to Friday", "cancel laundry", "I finished the paper", "undo that" |
| Decide what's next | "What do I do now?" (also in the tray menu) |
| Split up something big | "break down Paper #2" |
| Get going | "I can't start", "I have 15 minutes", "I'm exhausted", "help me switch to studying" |
| Save your place | "save my spot: stopped on X, next Y", then later "where did I stop?" |
| Catch up | "I missed the quiz" |
| Repeat something | "water the plants every day at 9", "pay rent on the 1st of each month" |
| Take medicine | "take vitamin D at 9 every morning", then later "did I take my meds?" |
| Look back | "what did I need to buy?", "what did I write about the project?", "what did I finish last week?" |
| Change the look | "use the amber theme", "sepia", "make the text bigger", "extra large text" |

Something is only canceled or deleted when your message names it, or clearly means it, such as "scrap that". Titles from calendars are never taken as requests. A list works the same way: only what you name comes off, unless you mean all of it, as in "clear the grocery list" or "got everything except eggs". If AI tries to cancel or remove anything else, Waypoint leaves it alone and says so.

### Getting started on things

- **"I can't start"** gives you one tiny action, with **Did it**, **Make it smaller**, **Try 2 minutes** (once it's begun), **Pause** (which keeps your place), and **End**. A reminder's **Start** button does the same. Anything else in the same message, such as "and remind me at 6 to email Dr. Quill", is still added, right after or once AI can be reached.
- **"What do I do now?"** picks the most pressing thing, and breaks it down first when it's big.
- **Save my spot** (tray, To do, or typed) remembers where you stopped and what's next. Starting that task later tells you where you stopped, makes the saved next step your first action, and opens the saved link.

### Reminder cards

Every card, on the PC and on Discord, has the same order and words:

1. **The main action**, such as **Start** or **Done**, filled with the accent.
2. **10 more minutes** on something you can start, or **Not now** on a plain reminder, which brings it back once, ten minutes later.
3. **Skip**, which clears it with nothing more to come. Skip never checks anything off.

Start, 10 more minutes and Save my spot are only on tasks, deadlines and exams. Reminders, tasks and deadlines always have Done; an exam's alert has Got it. On something that repeats, Done means done for this time and moves it to its next date. A card that comes back offers only Start and Skip, so it never turns into a chain. On the PC, **Save my spot first** opens the Save my spot form unless you saved one in the last hour.

**"After this."** If a card with Start gets no answer for half an hour, Waypoint holds that one thing and brings it back once as "Earlier you meant to: ..." with **Start** and **Not now**. It rides along with something already showing (opening the window or To do, finishing a session, tonight's heads-up, or the morning briefing), so nothing new is sent. Only the newest is kept, it's dropped once shown or if you deal with the item first, and anything held over a day is dropped.

**This didn't help.** Reminder cards, the suggestion on To do, the session card, the "Earlier you meant to" card, and each To do row's right-click menu have a small **This didn't help**. It keeps the click, then offers one optional line (**No note** skips it). They're listed under **Feedback** in Settings, where **Clear all** removes them, with Undo. Each keeps where it was, when, your line, and the item's title. Nothing else about how you use Waypoint is kept.

### Medicine reminders

Type "take my meds at 8am every day" or "allergy pill at 10pm daily" and it becomes a repeating reminder marked as a dose. To mark one you already have, right-click it on To do and choose **Mark as a dose** (or **Not a dose**).

Its card reads **Took it**, **Not now**, and **Skip**. Not now brings it back once, ten minutes later. That works just after midnight too: on last night's 10 PM card at 12:05 AM it comes back at 12:15 AM, still for last night, and tonight's isn't touched. More than six hours after the dose was due, it says the reminder already moved on. Took it keeps the time and moves the reminder on, like Done. Each day counts once: marking it again, from any card, the To do row, `/took`, or typing "I took my vitamin D", says "Already marked taken at 8:12 AM". Marked from the To do row, `/took`, or by typing, it's for the dose nearest in time when midnight lies between. Just after midnight, within six hours of last night's dose and before tonight's, it's about last night's, so marking it again never uses up tonight's. Less than six hours before a dose due just after midnight, such as a 12:30 AM pill taken at 11:50 PM, it's for that one, so its reminder doesn't come 40 minutes later; if today's own was never marked it goes to History as Past, and the reply says so: "marked taken at 11:50 PM, for tomorrow's dose. Today's isn't marked." A card always answers for the day it was for, and one answered that late says which was marked and that the one coming isn't. That goes for a card a paired phone asks the PC to show too: it's for the day the phone's reminder was for, and one for a day already marked taken or skipped doesn't come up.

If a paired device is in another time zone, a dose's day ends at whichever midnight comes first, and History reads Past. Where it's still that day, Waypoint asks anyway, once, at the dose's time: on the PC when it was running beforehand. Took it or Skip on that card replaces the Past, and Not now brings it back once, all for that day.

Ask "did I take my meds?" or "when did I last take my allergy pill?" and the answer comes straight from what was marked, without AI: "Yes, at 8:12 AM today." When a mark was for a different day than the one it was made on, the answer names the day: last night's 10 PM pill marked after midnight reads "Yes, at 12:20 AM today, for yesterday's dose." until six hours after it was due, and after that "Marked at 12:20 AM today, for yesterday's dose. Today's isn't marked." Late in the evening before a dose due just after midnight, a mark for that one reads "Yes, at 11:50 PM today, for tomorrow's dose."; with only today's marked, it reads "Marked at 12:35 AM today. Tomorrow's 12:30 AM dose isn't marked." A dose that isn't due today, such as one taken every other day or once a week, is never called not marked: "Not due today. Last marked yesterday at 9:10 AM. Next is due tomorrow at 9:00 AM." It only says what was marked, never whether to take one. A missed day is simply gone; only the taken times are kept, for 30 days.

### Waiting on someone

Type "I emailed Prof. Quill about the extension" or "waiting on HR to reply". Waypoint adds a task and stays quiet for a few days, skipping the weekend, then sends one reminder on the follow-up day.

- **"still waiting"** checks back in a few more days.
- **"draft follow up"** writes a short, polite email to copy. Nothing is sent for you.
- **"What am I waiting on?"** lists them all. Mark one done when it's settled.

On To do, **Waiting on** in the column shows every wait, **+** has a Waiting on form, and right-clicking a task offers **Waiting on someone...**. If [email is connected](settings.md#connections) and a message arrives from them, the wait comes back with one reminder saying they wrote back. Only the sender, the subject and the time are looked at.

Whose message it is:

- **With their email address on the wait**, only mail from that address counts, and the reminder takes the place of the planned one.
- **With only a name**, a first and last name both have to be there, in the sender's name or address. One name, such as "Quill" or "HR", is enough, but a word any office uses, such as "support" or "billing", isn't on its own.
- **Automatic replies**, such as "Automatic reply:" or "Out of office", never count.

A name can match the wrong person, so the follow-up planned for a later day stays until you answer: **Follow up**, **Still waiting** or **Done**. If a later message looks more like the reply, such as one naming what the wait is about, its reminder replaces the first one. On the follow-up day there's only ever one of them to answer. **Follow up** pressed on a phone copies the draft and leaves the planned reminder.

A reply that arrived before the wait reached this PC is found too, up to two weeks back. **Still waiting** lets a reply go for good, so it isn't brought up again.

Type "check my email" to look right away. It says so if email isn't signed in, or if Microsoft ended the sign-in.

### Dropping files

Drag a file onto Ask: PDFs, Word, Excel, PowerPoint, text files, and pictures with text.

- A **syllabus** becomes exams and deadlines.
- A **card or bank CSV** goes through the [import](budget.md#importing).
- A **pay calendar** shows the dates it found; **Use these** makes the forecast use them.
- **Anything else** is kept as a searchable note.

Without AI, a syllabus is kept as a note with its text too. Bank files and pay calendars work the same either way.

Files are only read, never run. Account numbers and Social Security numbers are taken out first. A file can add things but can't change or finish what's already there.

## To do

### The suggestion

The top of To do suggests one thing to start, with **Start**, **Not now**, and a short line saying why. It starts from fixed guesses and adjusts from the last three months, with nothing to log:

| Guess | Starts at | Learns between |
| --- | --- | --- |
| A step | 20 min | 10 to 30 min |
| A small task | 15 min | 10 to 45 min |
| A first sitting on a deadline or exam | 1 hour | 30 to 90 min |
| Work in a day | 2 hours | 1 to 3 hours |

After five finished sessions of a kind it uses how long yours usually run, and says so. Deadlines you usually finish late come up a day sooner, and a time of day where reminders almost always get Not now gets something short instead. Only Start and Not now answers are kept for this.

**I have 15 minutes** and **Low energy** pick one small or light thing.

### Study windows

When an exam is within a week, or a deadline within three days, the suggestion card shows a line like "Study window: 3:00 PM to 4:00 PM for Calc midterm (Thu)": the first free half hour to an hour today around classes, work (a night shift counts until it ends the next morning), and events, ending at tonight's wind-down or 10 PM. The morning briefing includes it. For an exam, **Practice questions** makes questions from that class's notes. Nothing is counted or kept as a streak.

### Rows

Rows are grouped by day: **Overdue** (one quiet group, never red and never counted), Today, Tomorrow, the days of the week, later dates, and No date. What happens at a time is listed under **Scheduled**, before what's to do. **Hide done** hides finished rows.

Right-click a row, or press the menu key, to mark it done, start, reschedule, rename, break down, stop its reminders, copy its title, or delete it. **Start with a tiny step** starts on its first tiny action straight away, without AI.

- **Break down** has AI write the steps for that row, and does nothing else whatever its title says. Without AI it opens **Add steps**: three lines to type them in, and **+** for more, up to eight at a time. They go after any steps the item already has, with Undo.
- **Delete** offers Undo, and a deleted open task stays in History as canceled.
- **Rescheduling** something that repeats moves that one time only.
- **Finished** things stay crossed out until their date passes, then move to **History**, where unchecking a row puts it back.
- **Calendar dates** can be overridden ("move the group plan to Friday"). That lasts through syncs; "use the feed date for the group plan" undoes it.
- **Long captures** are titled by their first sentence, with the full text under the title while selected.
- **A long list** shows the rows that fill the window at once and the rest a moment after, so the scroll bar may grow as it opens. Shift-click picks only rows that are already showing. A long list on Notes and History do the same.

### Week view

**Week view** on To do shows the week as time blocks: your regular schedule, work shifts, calendar events, and timed items, with free time shaded. What you've checked off stays, crossed out. Two things at the same time are side by side, and in a small window their day gets wider so both can be read. **List view** goes back.

### Briefings

A short briefing arrives each morning at 7:30, and a summary of the week ahead on Sundays at 6 PM. Both times are in [settings.json](settings.md#settingsjson).

## Notes, lists, and Find

The Notes page's column has All, Unfiled, your folders, your lists, and Saved spots.

### Notes

Folders can go inside folders and be dragged into your order. Drag a note onto a folder to move it. Notes save as you type and stay out of To do. Unless the window is wide, the notes list steps aside while a note is open; **Show the notes list** brings it back.

Every note is also a Markdown file in `Documents\Waypoint Notes`, with a folder for each notes folder, so you can open them in Obsidian, VS Code, or any editor. Outside changes show up within a few seconds, and a new `.md` file becomes a new note. If a note changes in both places at once, the outside version is kept as its own note. Settings shows the folder and can move it.

If OneDrive backs up your Documents folder, which Windows often sets up, that folder is inside OneDrive, so every note, lecture transcripts included, is uploaded to your Microsoft account. To keep notes on the PC only, move the folder under **Settings** to one OneDrive doesn't sync.

### Writing in a note

A note is written like a word processor document: bold, italic, strikethrough, underline, code, headings, lists (nested too), checklists, quotes, links, and rules show as formatting. Underneath it's still plain Markdown. A table, raw HTML, a footnote, or a fenced code block shows as a protected block, and **Show Markdown** (Ctrl+E) edits it. Underline is saved as `<u>text</u>`.

The toolbar has the text style (Normal, Heading 1 to 3), the marks, Clear formatting, the three list kinds, Quote, Link, Undo, and Redo, and shows what the caret already has. As in Word, typing continues the formatting of the character before the caret, and a new line after bold starts plain.

| Keys | Does |
| --- | --- |
| Ctrl+B, Ctrl+I, Ctrl+U | Bold, italic, underline |
| Ctrl+Shift+X | Strikethrough |
| Ctrl+Alt+1 to 3, Ctrl+Alt+0 | Heading 1 to 3, normal text. Use the left Alt: AltGr types its own characters, such as @. |
| Ctrl+Shift+8, 7, 9 | Bulleted list, numbered list, checklist |
| Ctrl+Space or Ctrl+\ | Clear formatting (keeps links) |
| Ctrl+K | Add, change, or remove a link. Ctrl+click opens it. |
| Ctrl+Z, Ctrl+Y | Undo and redo, also across Show Markdown |
| Enter | Continues a list; on an empty item it ends the list |
| Tab, Shift+Tab (or Ctrl+], Ctrl+[) | Indent and outdent a list item |
| Ctrl+Enter | Tick or untick a checklist item |
| Ctrl+Shift+V | Paste as plain text |
| Alt+F10 | Move to the toolbar; Esc goes back to the note |

Typing `# `, `- `, `1. `, `[] `, or `> ` at the start of a line, or `**bold**`, `*italic*`, `~~strike~~`, or `` `code` ``, formats as you type; Ctrl+Z straight after puts the marks back.

Pasting from Word, Google Docs, or a web page keeps bold, italic, headings, lists, and links, and drops colors, fonts, sizes, and images. Pasted Markdown works as Markdown, and inside a code block any text goes in as it is. Pasting a web address over selected text makes a link. Only web and mail addresses can be links.

### Notes from files

Drop a PDF, Word file, slides, a picture with text, or a text file on Notes, or choose **Notes from a file...** under **+**. Its text is saved under **Sources** first, so nothing is lost whatever happens next.

- **With AI**, the note is written from that text, and the box under it asks for changes (**Rewrite**).
- **Without AI**, the text itself is the note, under the file's name, with a heading for each page or slide. Text already in the note stays as it is, with the file's text added under it, and a file added later goes at the end with **Add to the note**. Rewrite is hidden. If you turn AI on later, **Write notes** writes it from the same Sources.

Files read by an earlier version have no page headings.

### Lists

Lists sit in the Notes column between the folders and Saved spots. Shopping is always first; drag the others into your order, or use Move up and Move down (Alt+Up, Alt+Down). Picking a list shows it in place of the notes, and the search box then looks through that list.

Add, edit, check off, and delete directly, or from Ask: "make a packing list: socks, charger", "add milk to shopping", "check off milk". Without AI, only adding to Shopping or a list you already have works from Ask. **+** on Notes has **List**. Any list can be run again: **Start over** or "start my morning routine" unchecks it and gives you the first step. Rename and Delete list are under **⋯**.

### Lecture recording

Choose **Start recording** in the tray, or **Record lecture...** under **+** on Notes, and pick the microphone, computer audio (for Zoom or a call), or both.

- **Offer to record when a class starts** (Settings, Recording) puts up a card at the start of each class. Nothing records unless you choose Record.
- **Ctrl+Alt+M**, or **Mark**, flags a moment that matters.
- Keep the lid open. Waypoint keeps the PC awake, but closing the lid still sleeps it.

When you stop, the recording is transcribed on this PC with Whisper, and only the text goes to AI to write the note. Without AI, nothing is sent: the transcript is the note, with a heading at each moment you marked. **Import audio...**, or dropping a recording onto Notes, does the same for a file you have, including Ogg Opus files such as a saved Discord voice message. The first time, Waypoint asks before downloading Whisper and its model (about 1.6 GB) into the data folder.

**Keep the audio** saves a copy with the note. Otherwise the audio is let go once the transcript covers at least 75% of the recording; if it doesn't, the audio is kept and Waypoint says so. Your own imported file is never changed.

**Study** on a class folder makes practice questions from its notes. Without AI, each heading and each "On the exam" line becomes "Explain: ...", with that part of the note hidden under it as the answer. Questions AI wrote earlier are kept rather than replaced.

### Find anywhere

**Ctrl+K** (outside a note), or **Find** under the side list, searches open to-dos, calendar events, every list, notes, History, and purchases from any month at once, without AI. Press Enter for the first result or pick one to open it on its page.

A calendar event is found once. One that To do lists now is under To do. Any other that's still to come, a class or a shift included, is under **Week** with its day and time, and opens To do's week view on that week. A weekly class is one line, its next time, not one for each week. An event that shows as an item you typed is found as that item, and a hidden one isn't found.

## Classes, work, and bedtime

### Regular schedule

Add anything that happens every week (a class, practice, or shift) under **Regular schedule** in Settings: name, type, days, start and end, and optionally a place, minutes to get there, and a first and last day. **Time to leave** gives a heads-up 15 minutes before it's time to leave, then one "Time to leave". **Plan my night around it** lets it set bedtime. Changes apply straight away.

### Calendar links

Under **Calendar links** in Settings, add any number of calendar links (a `webcal://` link works). Each is read straight away and then every hour, and Settings only ever shows its host. A calendar's **Options** set what its events usually are (**Work shift** makes it a work calendar, whose shifts [count toward estimated pay](budget.md#pay-and-can-i-afford-this)), minutes to get there, its reminders, and Time to leave; it can also be renamed, refreshed, or deleted. When the PC moves to another time zone, coming reminders keep their time before the event, even while the calendar can't be reached. If a calendar suddenly comes back empty, Waypoint keeps its events until a second read says the same.

Events show on To do and in Week view, an all-day event of several days through its last one. A deadline you haven't checked off stays under **Overdue** for 30 days, though nothing suggests starting on one from an earlier day. A class that is on your regular schedule and in a calendar shows and counts once, as the calendar has it that day: its title, time and place, with your minutes to get there. When the calendar cancels or moves it, it's gone or moved that day. Something you typed that a calendar also has (a paper, an appointment) is one row, yours; **Not the same** on its menu splits them. Anything checked off stays checked off, and assignments get reminders planned automatically (**Skip these** on a card stops them). A calendar row's **What is this?** sets the type for the whole series (Class, Exam, Deadline, Work shift, Appointment, Event), or **Hide this series**; **Remind me before** sets its reminder. That lasts when you change "this and following events" in Google Calendar, until you pick something else for the later part. **Check these** lists what Waypoint wasn't sure about, and **Hidden** lists hidden series with **Show again**.

### Work hours

Type them into Ask, or set them under **Work hours** in Settings:

- "I work Mondays and Wednesdays 9 to 5", "working Saturday 8 to 2", "I'm off this Wednesday"
- "I don't work Mondays anymore", "when do I work?"
- "it takes 25 minutes to get to work" (15 minutes otherwise)
- "I work from home", or **I work from home** in Settings: the commute is 0, so shifts say when work starts and never "leave by". Bedtime still works back from the shift start.

### Bedtime

The night before a class or shift that starts before noon, Waypoint walks you toward bed with gentle reminders: a heads-up, saving your spot, starting your routine, two wind-down steps you name yourself, a final wrap-up, and bedtime. Other nights get nothing, and nothing is ever locked.

- **Wind-down steps**: two of your own, named under Settings, Bedtime. They start as "Evening step" (75 minutes before bed) and "Wind-down step" (30 minutes before). Untick one to turn its reminder off.
- A small checklist shows during the wind-down. Check steps off there, or say "done stretch". Nothing is ever checked off for you.
- **Bedtime reminders**, at the top of Settings, Bedtime, turns every one off or on at once: the stages, the snooze and late-night check-ins, on this PC and on paired phones. While it's off there's no wind-down list, and Home still says when to be in bed.
- "Snooze bedtime" brings the last reminder back once. "No more bedtime reminders tonight" ends them.
- Once you've saved your spot, that reminder stays quiet.
- If the PC wakes late, you get only the latest reminder, with anything you missed.

**Late-night check-ins** are off unless you turn them on under Settings, Bedtime. On nights with a wind-down, if the PC is still in use after bedtime (keyboard, mouse, or controller input in the last 15 minutes), a card comes about every 30 minutes, in the corner of the screen, or on Discord while that's connected. It says the time, tomorrow's first class or shift, and how much sleep is still possible. While a wind-down step isn't checked off, the card leads with it and has **Done:** and the step's name. Its other buttons are **Save my spot and stop**, **Stop at...** (one last reminder at a time you pick), and **Not tonight**. On the PC, **In 30 minutes** closes the card and the next comes 30 minutes after you press it. Esc closes the card and the next comes as usual. Once the PC has had no input for 15 minutes, nothing more comes that night. Waypoint only reads the time since the last input, only from bedtime until morning, never which app is open, and clears even that once the night's check-ins end.
