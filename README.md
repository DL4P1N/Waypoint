# Waypoint

A personal daily assistant for Windows. It sits in the system tray, keeps everything in a local SQLite database, and uses Claude to sort whatever you type into tasks, deadlines, lists, expenses, and notes.

- **To do** with reminders, a "what do I do now?" suggestion, and help getting started on things
- **School**, for anyone with classes: course calendar sync, class schedules and alerts, lecture recording and transcription, study windows, practice questions
- **Shift work and sleep**, for anyone with set hours: work shifts, commute or work-from-home settings, and gentle bedtime reminders before early mornings
- **Budget**: budgets, a pay calendar, paycheck estimates from hourly shifts, "can I afford this?", a wait list, card balances, and a savings goal
- **Phone**: alerts, capture, and slash commands through a private Discord server
- **Home** first, in the pure-black look or one of four other backgrounds (Graphite, Midnight, Light, Sepia; see `docs/look.md`), with short calm animations that follow Windows' Animation effects
- **Phone apps**: an Android app and an iPhone app, each with every page, that sync straight with the PC over your Wi-Fi, with no server or account

Home, To do, the week view and Budget on the PC, then Home on the Light and Sepia backgrounds, with made-up data:

| Home | To do |
| --- | --- |
| <img src="docs/images/pc-home.png" width="400" alt="Home on the PC"> | <img src="docs/images/pc-todo.png" width="400" alt="To do on the PC"> |
| **Week view** | **Budget** |
| <img src="docs/images/pc-week.png" width="400" alt="Week view on the PC"> | <img src="docs/images/pc-budget.png" width="400" alt="Budget on the PC"> |
| **Home on the Light background** | **Home on the Sepia background** |
| <img src="docs/images/pc-home-light.png" width="400" alt="Home on the PC with the Light background"> | <img src="docs/images/pc-home-sepia.png" width="400" alt="Home on the PC with the Sepia background"> |

## Contents

- [Install](#install)
- [Ask](#ask)
- [To do](#to-do)
- [Notes, lists, and Find anywhere](#notes-lists-and-find-anywhere)
- [Classes, work, and bedtime](#classes-work-and-bedtime)
- [Budget](#budget)
- [Discord](#discord)
- [Settings, data, and backups](#settings-data-and-backups)
- [Server mode (retired)](#server-mode-retired)
- [Phone apps](#phone-apps)
- [Project layout](#project-layout)

## Install

1. Install the .NET 10 SDK. It includes the .NET 10 Desktop Runtime, which the installed app runs on. `install.ps1` checks for that runtime first and stops, changing nothing, if it's missing.
2. Install [Claude Code](https://code.claude.com) and sign in with your Claude plan. Sorting runs through `claude -p`, so it uses your plan's limits and needs no API key.
3. Run the installer:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\install.ps1
   ```

This runs the Core tests and stops, changing nothing, if any fail (`-SkipTests` installs without them). It then builds a small `Waypoint.exe` (the `Install` publish profile, which uses the installed runtime) into `%LOCALAPPDATA%\Programs\Waypoint`, adds a Start Menu shortcut, starts the app, and sets it to run at sign-in the first time (later installs leave that as you set it in Settings). Run it again after changing the code. To try changes without installing, use `dotnet run --project src/Waypoint.App`.

An update can't leave a half-copied install behind:

- Each build is copied whole into `versions\<time>-<commit>` and checked byte for byte against what was built before anything is stopped. A copy installed before versions were kept becomes the first version, so it can be gone back to.
- The running app is asked to close the usual way, so drafts are saved and a recording is finished. Once it says it's closing, it gets up to 2 minutes (`-CloseLimitSeconds`), and if it's still saving then, the install stops with nothing switched so nothing is lost. It's only stopped by force if it never answers within 20 seconds.
- The new `Waypoint.exe` is copied beside the old one, checked, and switched in by rename, keeping the old one as `Waypoint.previous.exe`. The shortcut and sign-in entry always start the same `Waypoint.exe`. Files the new version doesn't have are removed, and `current.txt` names the version in use. Until the switch is done the old files are only moved aside, so if anything goes wrong partway they're put back and the version that was running is started again.
- If the new version isn't still running after 8 seconds, it's removed and the previous version is put back and started, and the installer says so.
- The current version and the one that was running before it are kept, so a version you went back to isn't removed by the next install. To go back to the other one at any time:

  ```powershell
  powershell -ExecutionPolicy Bypass -File .\install.ps1 -Rollback
  ```

To try the installer itself, give it a folder of its own with `-InstallRoot <folder>`: a new or empty one, or one it installed into before, since it won't use a folder with other things in it. It then leaves the shortcut and sign-in entry alone and starts that copy as a trial run (`WAYPOINT_TRIAL=1`) on its own data folder (`-DataDir`, or `data` inside that folder), so it never opens your data or meets the installed copy. `-RunKey <registry key>` keeps that trial's sign-in entry in a key of its own, for trying that part. `-PublishedFolder <folder>` installs an already-built folder instead of building, and `-StartCheckSeconds` changes how long a new version has to stay running.

Left-click the tray icon, or choose **Open Waypoint**, to open the window on Home. A fresh copy shows a **Getting set up** card on To do with four steps: add a first task, add work hours, say how you're paid, and connect Discord. Each line opens the right place and goes away once it's done. **Hide this** puts the card away for good.

## Ask

Type whatever is on your mind into the Ask box on the right of the window, or choose **Ask Waypoint...** in the tray, and press Enter. Ask stays open on every page. Its example prompts can be clicked to fill the box.

Captures are saved before sorting, so nothing is lost when you're offline or out of usage. Anything unsorted is retried at the next capture or app start.

The same box changes things and answers questions:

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
| Change the look | "use the amber theme" |

### Getting started on things

- **"I can't start"** gives you one tiny action, with **Did it**, **Make it smaller**, and **Pause**, which keeps your place (the PC card also has **End**). A reminder's **Start** button does the same.
- **"What do I do now?"** picks the most pressing thing, and breaks it down for you first when it's big.
- **Save my spot** (in the tray, on To do, or typed) remembers where you stopped and what's next. Starting a task with a saved spot tells you where you stopped, makes the saved next step your first action, and opens the saved link.

### Reminder cards

Every card, on the PC and on Discord, keeps the same order and words:

1. **The main action**, such as **Start** or **Done**
2. **10 more minutes** on a card you can start, or **Not now** on a plain reminder, which brings it back once, ten minutes later
3. **Skip**, which clears it with nothing more to come

The main action is filled with the accent. Start, 10 more minutes and Save my spot are only on tasks, deadlines and exams; a plain reminder has Done and Not now. Reminders, tasks and deadlines, an assignment's nudge from the calendar included, always have Done; an exam's alert has Got it, since it comes before the exam. On something that repeats, such as a weekly deadline, Done means done for this time and moves it to its next date, on the PC and Discord alike.

A card that comes back offers only Start and Skip, so it never turns into a chain. Skip never checks anything off, and the item stays on your list. On the PC, **Save my spot first** opens the Save my spot form, unless you saved a spot in the last hour. Repeating reminders keep Done and a Not now that brings them back after their usual gap.

**"After this."** If a card with Start gets no answer for half an hour (on Discord, or left up on the PC), Waypoint holds that one thing and brings it back once as "Earlier you meant to: ..." with **Start** and **Not now**. It rides on something already showing, whichever comes first: opening the Waypoint window or To do, finishing a session with Did it, tonight's heads-up, or the next morning's briefing. Nothing new is sent for it. Only the newest is kept, so a new one replaces an older one. Once it's been shown, it's gone whatever you choose, and nothing older comes back after it. It's also dropped if you start, finish, move, snooze, or delete that item first, or say its reminder didn't help. Anything held for more than a day is dropped.

**This didn't help.** Reminder cards, the suggestion on To do, the session card, the "Earlier you meant to" card, and each To do row's right-click menu have a small **This didn't help**. It keeps the click straight away, then offers one optional line; **No note** keeps it without one. On Discord the line is a small form. They're listed under **Feedback**, last on Settings, where **Clear all** removes them, with Undo to put them back. Each one keeps where it was, when, the line if you added one, and the item's title, so it still reads after the item is gone. Nothing else about how you use Waypoint is kept, and nothing asks again later.

### Medicine reminders

Type something like "take my meds at 8am every day" or "allergy pill at 10pm daily", and it becomes a repeating reminder marked as a dose. To mark a repeating reminder you already have, right-click it on To do and choose **Mark as a dose** (or **Not a dose** to undo it).

Its card, on the PC and on Discord, reads **Took it**, **Not now** (back once, ten minutes later), and **Skip**. Took it keeps the time for that day and moves the reminder to its next time, the same as Done, and it shows as finished in History. Each day counts once: if it was already marked, from any card, the To do row, `/took`, or typing "I took my vitamin D", you get "Already marked taken at 8:12 AM" and nothing is kept twice.

Ask "did I take my meds?", "did I take vitamin D today?", or "when did I last take my allergy pill?" and the answer comes from what was marked, straight away and without Claude: "Yes, at 8:12 AM today." or "Not marked today. Last marked yesterday at 8:05 AM." With more than one dose, each gets its own line. It only says what was marked, never whether to take one.

There's nothing to keep up. A day that goes by unanswered is simply gone, with nothing counted and nothing coming back about it. Only the taken times are kept, for 30 days.

### Waiting on someone

Type "I emailed Prof. Quill about the extension" or "waiting on HR to reply". Waypoint adds a task for it and stays quiet for a few days, skipping the weekend, so it isn't picked by "I can't start" or the 15-minute button. On the follow-up day you get one reminder.

- **"still waiting"** checks back in a few more days.
- **"draft follow up"** writes a short, polite email to copy. Nothing is ever sent for you.
- **"What am I waiting on?"** lists them all.
- When it's settled, mark it done like anything else.

On To do, **Waiting on** in the column shows every wait, + has a Waiting on form where only Who needs filling in, and right-clicking a task offers **Waiting on someone...**. A wait's own menu has Copy follow-up draft, Still waiting, and Not waiting anymore.

If email is connected (Settings, Connections, and **Connect email** in the tray menu) and a message arrives from them, matched by the address you gave or their name, the wait comes back with one reminder saying they wrote back. Only the sender and subject are looked at.

### Dropping files

Drag a file onto Ask or the Ask Waypoint window: PDFs, Word, Excel, PowerPoint, text files, and pictures with text.

- A **syllabus** becomes exams and deadlines.
- A **card or bank CSV** goes through the import.
- A **pay calendar** shows the dates it found. Choose **Use these** or type yes, and the forecast uses those exact dates.
- **Anything else** is kept as a searchable note.

Files are only read, never run. Account numbers and Social Security numbers are taken out first. A file can add things but can't change or finish what's already there.

## To do

### The suggestion

The top of To do suggests one thing to start, with **Start** and **Not now** and a short line saying why. It starts from fixed guesses and adjusts from the last three months, with nothing to log:

| Guess | Starts at | Learns between |
| --- | --- | --- |
| A step | 20 min | 10 to 30 min |
| A small task | 15 min | 10 to 45 min |
| A first sitting on a deadline or exam | 1 hour | 30 to 90 min |
| Work in a day | 2 hours | 1 to 3 hours |

After five finished sessions of a kind, it uses how long yours usually run, and says so ("usually takes you about 30 min"). If most deadlines get checked off late, they come up a day sooner. If reminders at a time of day almost always get Not now, it offers something short then, unless something is pressing. Only Start and Not now answers on reminder cards are kept for this.

### Study windows

There's nothing to set up. When an exam is within a week, or a deadline within three days, the suggestion card shows a line like "Study window: 3:00 PM to 4:00 PM for Calc midterm (Thu)". It's the first free half hour to an hour today around classes, work, and events, ending where tonight's wind-down starts or at 10 PM. The morning briefing includes it too. For an exam, **Practice questions** makes questions from that class's notes.

It's worked out fresh each time, so a skipped window is simply gone. Nothing is counted, logged, or kept as a streak.

### Working with rows

Rows are grouped by day: **Overdue** for anything open from before today, then Today, Tomorrow, the days of the week, later dates, and No date. Overdue is one quiet group, never red and never counted, and Discord uses the same word.

Right-click a row, or press the menu key, to mark it done, start, reschedule, rename, break down, stop its reminders, copy its title, or delete it. **Start with a tiny step** starts it on its first tiny action straight away, from the fixed list and without Claude, while **Make it smaller** on a session card asks Claude for a smaller one.

- **Delete** always offers Undo, and a deleted open task stays in History as canceled.
- **Rescheduling** something that repeats moves that one time only.
- **Finished** things stay on the list, crossed out, until their date passes (or through the next day if they have none). Then they move to **History**, where unchecking a row puts it back.
- **Course calendar dates** can be overridden ("move the group plan to Friday"). That lasts through syncs, and "use the feed date for the group plan" undoes it.
- **Long captures** are titled by their first sentence. The full text shows under the title while selected, or with **Show full text**.

### Briefings

A short briefing arrives each morning at 7:30, and a summary of the week ahead on Sundays at 6 PM. Both times can be changed (see [settings.json](#settingsjson)).

## Notes, lists, and Find anywhere

The side list has Home (the page that opens first), To do, Notes, Budget, History, and Settings, each with a line icon, then Find. To do holds tasks only. Your lists are on the Notes page, in its column below the folders. Each page has a column with search and a **+** button for adding things without Ask.

| Shortcut | Does |
| --- | --- |
| Ctrl+1 to Ctrl+6 | Switch page: Home, To do, Notes, Budget, History, Settings |
| Ctrl+F | Search this page. On Home, which has no search of its own, it opens Find. |
| Ctrl+N | Add the page's usual kind straight away: a task on To do (a waiting-on item while **Waiting on** is open), an expense on Budget, a note on Notes. **+** still lists every kind. |
| Ctrl+K | Find anywhere (in a note, Ctrl+K is the link box) |
| Ctrl+E | Show a note's Markdown text, or the formatted note again |
| Ctrl+Alt+M | Mark a moment while recording |
| Ctrl+Alt+R | Bring the newest corner card forward, while one is up. Esc on a card answers it with the gentlest choice: Not now, 10 more minutes, or Still waiting, or it closes unanswered. |

### Lists

Lists live in the Notes column, as their own group between the folders and Saved spots, under a small **Lists** label. Shopping is always first; drag the other lists, or use Move up and Move down on their right-click menu or Alt+Up and Alt+Down, to put them in your order. Picking a list shows it where the notes list and the note were, and picking a folder, All, Unfiled, or Saved spots brings the notes back. While a list is open, the search box looks through that list.

Add, edit, check off, and delete directly, or from Ask: "make a packing list: socks, charger", "add milk to shopping", "what's on my shopping list", "check off milk". **+** on Notes has **List** for a new one. Any list can be run again: **Start over** (shown once something is checked) or "start my morning routine" unchecks it and gives you the first step. Rename and Delete list are under **⋯** beside the title and on the list's right-click in the column. Notes can't be dragged onto a list.

### Notes

The Notes column has All, Unfiled, your folders (folders can go inside folders, and can be dragged into your order), your lists, and Saved spots. Drag a note onto a folder to move it. Unless the window is wide, the notes list steps aside while a note is open so the note has room; **Show the notes list** brings it back. Notes save as you type, and stay out of To do until you search for them. Every note is also a Markdown file in `Documents\Waypoint Notes`, with a folder for each notes folder, so you can open them in Obsidian, VS Code, or any editor. Outside changes show up within a few seconds, and a new `.md` file becomes a new note. If a note changes in both places at once, the outside version is kept as its own note. Settings shows the folder and can move it.

#### Writing in a note

A note is written like a word processor document. Bold, italic, strikethrough, underline, code, headings, bulleted and numbered lists (nested too), checklists, quotes, links, and rules show as formatting, with no Markdown marks. Under the hood the note is still plain Markdown in the same `.md` file, so nothing is lost: a table, raw HTML, a footnote, or a fenced code block that the editor can't format shows as a protected block of its Markdown, and **Show Markdown** (Ctrl+E) lets you edit it. Underline is saved as `<u>text</u>`.

A toolbar above the note has a text style menu (Normal, Heading 1 to 3), Bold, Italic, Underline, Strikethrough, Code, Clear formatting, Bulleted list, Numbered list, Checklist, Quote, Link, Undo, and Redo. Each button shows whether the caret or selection already has that formatting. As in Word, the caret has the formatting of the character before it, or at the start of a line the one after it, and typing there continues it. A new line after bold starts plain.

| Keys | Does |
| --- | --- |
| Ctrl+B, Ctrl+I, Ctrl+U | Bold, italic, underline |
| Ctrl+Shift+X | Strikethrough |
| Ctrl+Alt+1 to 3, Ctrl+Alt+0 | Heading 1 to 3, normal text |
| Ctrl+Shift+8, Ctrl+Shift+7, Ctrl+Shift+9 | Bulleted list, numbered list, checklist |
| Ctrl+Space or Ctrl+\ | Clear formatting: takes bold, italic, underline, strikethrough, and code off, and keeps links |
| Ctrl+K | Add, change, or remove a link. Ctrl+click opens it, or starts an email for a mail address. |
| Ctrl+Z, Ctrl+Y | Undo and redo, a burst of typing at a time. They carry on across Show Markdown, so the last change is undone whichever view it was made in. |
| Enter | Continues a list or checklist. On an empty item it ends the list. At the start of a table it adds a line above the table. |
| Tab, Shift+Tab (or Ctrl+], Ctrl+[) | Indent and outdent a list item |
| Backspace at the start of an item | Takes the bullet off first |
| Ctrl+Enter | Tick or untick a checklist item (you can also click its box) |
| Ctrl+Shift+V | Paste as plain text |
| Alt+F10 | Move to the toolbar. Left and Right go between its buttons, Enter or Space uses one, and Esc goes back to the note. |

Typing `# `, `## `, `### `, `- `, `* `, `1. `, `[] `, or `> ` at the start of a line makes a heading, list, checklist, or quote, and `**bold**`, `*italic*`, `~~strike~~`, or `` `code` `` formats when the closing mark is typed. Ctrl+Z right after puts back the marks you typed.

Pasting from Word, Google Docs, or a web page keeps bold, italic, headings, lists, and links, and drops colors, fonts, and sizes. Images are left out. Pasting Markdown text works as Markdown. Pasting a web address over selected text makes the text a link, and pasting several lines into a list item or quote makes each line an item or quote line. Only web and mail addresses can be links: any other link that's pasted, or typed in Show Markdown, becomes its text. Links a note already had when it was opened are left as they are.

### Lecture recording

Choose **Start recording** in the tray, or **Record lecture...** under + on Notes, and pick the microphone, computer audio (for Zoom or a call), or both.

- Turn on **Offer to record when a class starts** under Recording in Settings to get a card at the start of each class. Nothing records unless you choose Record.
- Press **Ctrl+Alt+M**, or **Mark** at the top of Waypoint, to flag a moment that matters.
- Keep the lid open. Waypoint keeps the PC awake, but closing the lid still sleeps it.

When you stop, the recording is transcribed on this PC with Whisper, and only the text goes to Claude to write the note. **Import audio...** under +, or dropping a recording onto Notes, does the same for a file you already have, including Ogg Opus files such as a saved Discord voice message. The first time, Waypoint asks before downloading Whisper and its model (about 1.6 GB) into the data folder.

**Keep the audio** saves a copy with the note for playback. Otherwise the audio is let go once the transcript is saved and covers most of the recording (at least 75%). If it doesn't, the audio is kept with the note and Waypoint says so. Your own imported file is never changed.

**Study** on a class folder makes practice questions from its notes. An exam with no class folder asks which folder to use and remembers it.

### Find anywhere

**Ctrl+K** (outside a note), or the button under the side menu, searches open to-dos, every list, notes, History, and purchases from any month at once, without Claude. Press Enter for the first result or pick one to open it on its page. A list entry shows as Notes and its list, such as "Notes, Shopping list".

## Classes, work, and bedtime

### Calendar feed

Paste your calendar feed link (a `webcal://` link works) under **Connections** in Settings and choose **Save**. It's read straight away and then every hour. Upcoming events show alongside your captures, anything you check off stays checked off, and assignments get reminders planned automatically. **Skip these** on a card stops them for that assignment. The link isn't shown again: paste a new one to replace it, or **Remove** it.

### Classes

Add classes under **Classes** in Settings: name, days, start and end times, and optionally the place and travel minutes. Pick the term's first and last day with the buttons below. **Edit** fills the form to change a class, and **×** removes it. Changes apply straight away.

Leave time is the class start minus travel time. You get a warning 15 minutes before that, then one "Time to leave" message.

### Work hours

Type them into Ask, or set them under Work in Settings:

- "I work Mondays and Wednesdays 9 to 5"
- "working Saturday 8 to 2", "I'm off this Wednesday"
- "I don't work Mondays anymore", "when do I work?"
- "it takes 25 minutes to get to work" (the commute is 15 minutes otherwise)
- Commute settings: set the minutes, or if you work from home, say "I work from home", or tick **I work from home** under Work in Settings. That sets the commute to 0. Shifts then say when work starts ("Work starts: 9:00 AM") and never "leave by". Bedtime still works back from the shift start, and classes still get leave times. Unticking it goes back to 15 minutes.

### Bedtime

The night before a class or shift that starts before noon, Waypoint walks you toward bed with gentle reminders: a heads-up, saving your spot, starting your routine, two wind-down steps you name yourself, a final wrap-up, and bedtime. Bedtime works back from whichever comes first. Other nights get nothing.

- **Wind-down steps**: two steps of your own, each with its own reminder, named under Settings, Bedtime. They start as "Evening step" (75 minutes before bed) and "Wind-down step" (30 minutes before). Untick one there to turn its reminder off. In the file they're `eveningStepName` and `eveningStepMinutes`, and `windDownStepName` and `windDownStepMinutes`, where null turns that step off.
- A small checklist shows in the list during the wind-down. Check steps off there, or say "done" and the step's name, like "done stretch" or "stretch done". Nothing is ever checked off for you.
- "Snooze bedtime" brings the last reminder back once. "No more bedtime reminders tonight" ends them.
- Once you've saved your spot, that reminder stays quiet and the wrap-up says your spot is saved.
- If the PC wakes late, you get only the latest reminder, with anything you missed.
- The window's colors stay the same at night.
- **Late-night check-ins**: on nights with a wind-down, if the PC is still in use after bedtime (keyboard, mouse, or game controller input in the last 15 minutes), a Discord card comes about every 30 minutes, starting 30 minutes after the bedtime reminder. It says the time, the first class or shift tomorrow and when to leave, and how much sleep is still possible if you stop now. While a wind-down step whose reminder is on isn't checked off, the card leads with it and has **Done:** and the step's name to check it off, so there's no separate repeating reminder for them. Its other buttons: **Save my spot and stop** opens the Save my spot form and ends them for the night, **Stop at...** picks a time for one last reminder, and **Not tonight** ends them. A button on an old card only works for the night it was sent. Once the PC has had no input for 15 minutes, nothing more comes that night. "No more bedtime reminders tonight" ends them too. They only go to Discord, never as a PC notification. Waypoint only reads the time since the last input (and, for controllers, only whether one's state changed), only from bedtime until morning, and never which app is open. Once the night's check-ins end, or the next time the app starts or closes after that night, even the time of the last one is cleared. They are off unless you turn them on under Settings, Bedtime (`lateCheckIns` in the file).

## Budget

Each category is weekly or monthly, and new ones are monthly. A weekly budget is the monthly amount spread over the weeks. Type "make groceries monthly", "make wants weekly", "rename wants to fun", or "my budget is $400 a month" to see what's safe to spend today.

### Pay and "can I afford this?"

Say how you're paid ("I get paid on the 1st and 15th, about $850") and the Budget page shows what's expected, what's due before payday, and how low checking gets. If you're paid hourly, enter your hourly pay under Work in Settings and paychecks are estimated from your shifts.

Ask **"can I spend $65?"** to see what a purchase does to checking before the next paycheck, and whether checking stays above the **checking minimum** ($150, the least you keep there). The **cushion** is the separate savings account, with its own $500 goal. After you set its balance, money that leaves checking for it raises it: a row that reads as the brokerage (`checkingDescriptors` in the bank profiles) in an imported checking CSV or in what bank sync reads from checking. The same transfer in a CSV and bank sync, same cents within 2 days, counts once, as does one an older Fabrikam deposit email already added, and bank sync reading the same rows again adds nothing. Bank sync can't link the cushion itself today. A balance set straight from the bank, like a typed one, already holds everything up to its day, so only later transfers are added to it.

### Wait list

"I want headphones for $80" parks a purchase for 48 hours ("make the wait list 24 hours" changes that). When the wait is over, its card has **Bought** and **Skip**.

### Worth a look

The Budget overview's **Worth a look** says what's going on and what would help: a category over its budget, or "Contoso Card is at 35%. Paying $125.00 brings it down to 30%." for a card over 30% of its limit or over the balance you asked to hear about. Cards with a closing day say when they close.

### Importing

**Import card or bank CSV...**, in the tray or on Budget, adds purchases from an export and opens Purchases, which says how many still need a category. Grocery store purchases go in Groceries. Which bank an export belongs to comes from the [bank profiles](#bank-profiles). Money is never read from email: bank sync and bank files bring it in.

Money that leaves checking shows up in checking right away, even before a checking export has it: a card payment in the card's own export (but not a rewards or statement credit). It lowers checking as well as paying down the card. When a checking export later brings the same payment or transfer, its row takes the stand-in's place, so the money only comes out of checking once. A transfer to savings in a checking export raises the first savings account by the same amount; the checking profile's `savingsDescriptors` says how those transfers read.

### Bank sync with Teller

Waypoint can read your bank and card accounts through [Teller](https://teller.io), using a free Teller developer account of your own. CSV import keeps working beside it. Set it up under **Settings**, **Budget**, **Bank sync with Teller**:

1. **Make a free Teller account** at teller.io, and use its development environment: it's free, reads real banks, and allows 100 bank logins.
2. **Copy your application ID** (it starts with `app_`) from the Teller dashboard into the box, and **Save**.
3. **Pick the teller.zip you downloaded** after making a certificate in the dashboard. It holds `certificate.pem` and `private_key.pem`.
4. **Link a bank.** Teller Connect opens in your default browser, on a page Waypoint serves only on this PC (`http://127.0.0.1` at a random port, under a one-time address). Log in to your bank there. Your bank password goes to Teller and your bank, never to Waypoint.

Each linked bank shows its accounts, what each counts as in the budget (**Change** picks another account of the same kind), **Link again** for when the bank wants you to log in again, and **Remove**. It syncs when Waypoint opens, every few hours after, and on **Sync now**. Card and checking purchases land like imported ones, pending ones straight away. Other money leaving checking, once posted, confirms [scheduled transfers](#transfers-and-investing) and moves savings and the cushion, and money back from savings comes off savings. A card's own balance and checking's available balance are set from the bank. A purchase that also came by a CSV or typing counts once, and a pending charge that posts, even under a new ID or with a tip added, stays one purchase. Problems are said in plain words on the same page and under Connections: a bank that wants you to log in again, a certificate Teller turned down, being offline, and running out of the 100 free logins.

**Privacy.** Your bank data goes only between your PC and Teller, using your own certificate. There's no Waypoint server and no shared key. The certificate, private key, and each bank's access token are kept in `teller.token` in the data folder, encrypted to your Windows user, and never in `settings.json` or the database. Teller's terms say never to share or distribute your private key, so don't.

**Terms.** Teller's developer terms are for your own internal business purposes, so each person uses their own Teller account rather than sharing one.

### Savings goal

Set one goal: "I want to save $500 by March", or **+** then **Savings goal**. A date is optional. Progress counts money added to savings, cushion, and invested balances since you set it. "Can I spend $65?" then also says whether the purchase would push the goal back. Use "how's my savings goal?" to check and "drop my savings goal" to remove it.

### Transfers and investing

Scheduled transfers are added like bills: "Fabrikam transfer is $100 on the 3rd" or "invest $50 on the 10th". Until payday shows each from the last five weeks as **Confirmed** or **Not seen yet**, checked against imported checking CSVs and the checking account bank sync reads. Either one confirms a transfer the same way: about the same amount, from 3 days before its date to 7 after, and a row that reads like a transfer or has a word from its name, so rent of the same amount doesn't count. The same transfer in a CSV and bank sync, same cents within 2 days, counts once. A transfer to the brokerage raises the [cushion](#budget) and one to savings raises the first savings account, from a CSV row or bank sync alike, and money back from savings lowers it. A savings account linked through bank sync keeps the bank's own balance instead. When bank sync confirms a transfer that left checking in the last week and raised the cushion, Waypoint says "$100.00 deposit, Added to your cushion", once, as the old Fabrikam deposit emails did. A confirmed transfer to savings says nothing, since those emails never told of savings. The phone's Until payday shows the same, since what bank sync saw syncs to it. Only a checking CSV that covers the days after a transfer can show it as missed. A transfer gets 4 days to show up. For investing, Waypoint sees the money move, not the purchase inside Fabrikam.

### Net worth, history, and credit score

- **Net worth** is recorded once a day whenever the budget is worked out. Balances shows the last 90 days and each month's change.
- **Monthly summary** compares a month's spending by category with the month before, plus paychecks, income, and net worth. Or ask "how did I do last month?" or "how was October?"
- **"Show spending patterns"** looks at your habits, only when you ask. Spending review ends with **What's helping**: how many parked purchases you let go, and how often a category came down after going over.
- **Credit score**: "credit score 720 on ScoreCheck", or **+** then **Credit score**. "What's my credit score been?" lists them. Waypoint only keeps what you type and never looks a score up.

## Discord

Discord gives you alerts and capture on your phone. With it set up, every alert goes there alone. If Discord can't be reached after about 5 minutes of retries, the alert shows on the PC instead.

### Setup

1. Create a private server with channels for capture, alerts, and budget. To-do, lists, notes, and history channels are optional, for pinned views. For notes and lists on the phone, also make two **Forum** channels, one for notes and one for lists (see [Notes and lists forums](#notes-and-lists-forums)).
2. At the [Discord Developer Portal](https://discord.com/developers/applications), create an application, add a bot, turn on **Message Content Intent**, and copy its token.
3. Under **OAuth2 > URL Generator**, pick the `bot` and `applications.commands` scopes, then the View Channels, Read Message History, Send Messages, Embed Links, Add Reactions, and Pin Messages permissions. Open the link to invite the bot. (Where Pin Messages isn't listed, Manage Messages covers it. A bot invited before needs the new link once.) The notes and history channels need nothing more: forms, menus, and Back and Next buttons work with these permissions. For the forums, also pick **Send Messages in Threads**, **Manage Threads**, **Manage Messages**, and **Manage Channels**, and invite the bot again with the new link. Create Public Threads isn't needed, since a forum post only needs Send Messages.
4. Turn on Developer Mode in Discord, then right-click to copy your user ID and each channel ID.
5. Enter them under **Discord** in Settings, choose **Save**, then **Send test message**. The two forum IDs go in the optional **Forum channel IDs** boxes.

Keep the token private. A token typed in Settings is kept encrypted on the PC. Alerts are sent from the PC, so it has to be on.

### Capture channel

Anything you type there arrives right away while the PC is on and gets its answer as a reply. Questions like "what do I do now?" or "can I spend $40?" work too. Messages sent while the PC was off are picked up when it's back. Pictures, PDFs, Office files, and text files up to 10 MB are read like a dropped file, and a bank CSV goes through the import.

A voice message, or an audio file up to 5 minutes, is turned into text on the PC with the same Whisper used for lectures, then taken exactly as if you'd typed it. The reply shows what was heard, so a mis-hearing is easy to spot. Until speech to text is set up (the first **Import audio...** on Notes asks), or if it doesn't work that time, the voice note is kept in the data folder and read later on its own, and the reply says so once. The audio is deleted once its words are saved. Anything over 5 minutes is a recording: add it on the Notes page on the PC.

### Slash commands

These answer without waiting on Claude. `/help` lists them.

| Command | Does |
| --- | --- |
| `/now` | The next thing to do, with a Start button |
| `/today`, `/todo` | Today, or the week |
| `/budget`, `/afford` | Budget, and whether you can afford something |
| `/lists`, `/waiting` | Your lists, and what you're waiting on |
| `/add` | Add an item with a title and an optional date, time, and kind. A time with no kind makes a reminder. |
| `/done`, `/move`, `/start` | Suggest items as you type, and ask which one when the name isn't exact. `/move` can change only the time. `/start` alone starts on the most pressing thing. |
| `/took` | Marks a dose taken, once for its day. It suggests only doses, and needs no name when there's just one. |
| `/spent` | Add a purchase |
| `/check`, `/listadd` | Check off or add to a list (`/listadd` takes several with commas between) |
| `/new` | Opens a form to add a task, deadline, reminder, event, or exam, with a day, time, end time for events, and class or filter, the same as the **+** form on To do |
| `/notes` | Your note folders, one folder, or a search of your notes |
| `/history` | What was finished, canceled, reopened, or went past, with the History page's filters, a search, and a menu to reopen one |
| `/search` | Looks through To do, lists, notes, History, and purchases the way Find anywhere does. Pick a result to open it. |
| `/purchases` | This month's purchases, newest first, with the month before a press away. The budget view has a Purchases button too. |
| `/settings` | Work hours, bedtime, theme, and how each connection is doing, with forms to change bedtime and work hours. Tokens and links are never shown or asked for. |
| `/order` | Move To do filters, lists, or note folders up or down, the same as dragging them on the PC |
| `/snooze`, `/save-spot` | Snooze, or save your spot. `/save-spot` with nothing typed opens a short form. |
| `/pinhere`, `/unpin` | Keep a pinned view in this channel, or stop |

Dates can be typed as today, tomorrow, friday, next monday, in 3 days, 11/14, Nov 14, or 2026-11-14, and times as 3pm, 3:30 pm, or 15:30.

On alerts, reacting ✅ or ⏰, or replying `done` or `snooze`, works like the buttons. A handled alert turns gray. Only your user ID is listened to.

### Pinned views

Pinned views keep To do for the week, Waiting on, Budget, each list, the notes folder index, and History in one message each that's edited in place, without notifying your phone. `toDoChannelId`, `listsChannelId`, `notesChannelId`, and `historyChannelId` place them automatically, or use `/pinhere`. The To do view has a menu to mark things done, and each list has one to check things off. Views update within about a minute, or right away after a change from Discord.

A view too long for one Discord message shows a page at a time with Back and Next, and says which page it's on. A view that changes goes back to its first page.

### Notes channel

The pinned notes view lists every folder with how many notes it holds, with **Search notes** and **New note**. Pick a folder to see its notes, and a note to read it, a page at a time, with tables written as lines. What's opened from the pinned view comes as a reply only you see, so the index stays put.

A file sent in the notes channel becomes a note the same way dropping it on the Notes page does, including notes from PDFs and slides, and the note is shown when its notes are written. Recordings sent there get a reply that phone recordings aren't supported yet. Files sent there are only seen while Waypoint is connected, so send them again if it was off.

### Notes and lists forums

Notes and lists can each live in a Discord forum channel, one post per note and one per list, which reads well on a phone. Set the notes forum and the lists forum under **Discord** in Settings, or as `notesForumChannelId` and `listsForumChannelId` in settings.json. The pinned notes view and pinned lists keep working beside them.

- **Notes forum:** every note gets a post named after it, tagged with its folder (a folder inside another is tagged "Parent / Child" when that fits in 20 characters). Waypoint makes and keeps the tags itself. A forum holds at most 20 tags, so past 20 folders the rest have no tag, and Settings says so. The note's text shows in Waypoint's own messages, split over several when it's long, with tables written as lines. Sources and transcripts stay on the PC and show only as a line such as "Sources: 2 files, kept on the PC".
- **Typing in a note's post** adds what you type at the end of that note as a new paragraph, the same as typing it on the PC, so its `.md` file and History follow. The post updates, and your message is taken away once it's saved. A file sent there joins that note's Sources, the same as dropping it on the note.
- **Edit** under each part opens that part's Markdown in a form (a part holds at most 3,000 characters, so there's room to add). Saving replaces just that part, straight away. If that part changed since the form opened, nothing is replaced: the lines you changed or added go at the end of the note under a "From Discord" line, and the reply says so. If it can't be saved at all, the reply holds what you wrote, ready to copy.
- The posts show checkboxes as ☐ and ☑, the way lists do, and underlined text as Discord's underline.
- **A new post** in the notes forum becomes a note: its name is the title, its first tag picks the folder (no tag means Unfiled), and its first message is the text. Files in it become the note's sources, and with no text, notes are written from them. Waypoint then shows the note in its own messages in that post.
- **Lists forum:** every list gets a post, Shopping first, with a menu to check things off (25 at a time, with Back and Next) and Start over once something is checked off. Typing in a list's post adds each line, or each part between commas, as an entry, the same as `/listadd`. A comma inside a number, as in 1,000 piece, keeps the entry whole. Back and Next keep Start over and the line about typing there. A new post makes a new list, with its first message's lines as entries.
- Changes on the PC (edits, new notes, renames, folder moves, list changes) show in the posts within about a minute, and only messages whose text changed are edited. A new title waits until it has stayed the same for about two minutes, since each rename leaves a "changed the post title" line in the post. Renaming a list keeps its post. Waypoint's own notices in a post (a file that couldn't be added, the ✅ hint) are cleared away after an hour, or sooner when a new part of the note goes under them. A post deleted on Discord is made again; the note or list is never touched. Deleting a note or list on the PC deletes its post, since it can be brought back from History, and then gets its post back. If something typed in that post hasn't been read yet, the post is archived instead, with a message saying it wasn't added, so those words aren't lost. Typing in a post whose note was deleted gets the same answer and stays where it is.
- When a note's post has to be made again somewhere else (its first message was deleted, or the notes forum changed in Settings), the old post gets a link to the new one and is archived. Anything typed in the old post still goes to the note. A new post in the lists forum named like a list that already has one (any capitals) adds its lines to that list and links to its post.
- Without Manage Messages, saved messages get a ✅ instead of being taken away, and the post says once which permission would clear them. Without Manage Channels, posts still work but folders get no tags. Without Manage Threads, posts you started can't be renamed or deleted by Waypoint.
- Only your user ID is listened to, and only what you type: Discord's own notices, such as "changed the post title", are left alone. Messages typed while Waypoint was off are read within a few minutes once it's back, even when there are many. A post or message Discord can't hand over right then (a failed read or a file that won't download) is left in place and tried again, never taken as empty.

### History channel

The pinned History view shows recent activity with **All**, **Completed**, **Canceled**, **Reopened**, and **Past** buttons, **Search**, and a **Reopen one** menu that puts something back the same way the History page does.

### Payment app money

Money that comes in through your payment app (Tailspin Pay in the built-in [bank profiles](#bank-profiles)) is never assumed to be a repayment. It's seen in three places: a transfer from the app into checking, through bank sync or a checking CSV, and the app's own CSV export (**Import card or bank CSV...** reads it too, with who sent each payment and their note). Each one asks on Budget's Overview, and in a card in the capture channel when Discord is set up, "$18.50 came in from Alex Rivera for tacos on Dec 1. What was it?", with three equal answers:

- **Paid me back for what I bought**, then pick one or more recent purchases with money left to pay back. The money fills each one in the order picked, and each share can be changed before saving. Each share comes off its purchase's spending, never past what it cost. If some is left over, it asks what the rest was: money earned or given, or your own money moved.
- **Money I earned or was given** counts as income.
- **Moved my own money** isn't counted anywhere.

Answers from the last 30 days stay under **Answered lately** with **Change**, which asks again and takes back what the old answer did. Questions and answers sync with the phone, which asks the same way. In Discord you can also reply to the card with the purchase's name ("Trader Joes" finds "TRADER JOES #123"), "income" or "a gift", or "my own money", or type "that was Chipotle" in Ask. A reply can name several purchases ("lunch and groceries"); names that find nothing are said back, and the rest of the money is asked about. The same money seen by bank sync and in a checking CSV a day or two apart asks once, and so does the same money seen by bank sync on the PC and in a checking CSV on the phone the same day. Payments matched to a purchase before this came in stay on that purchase's repaid amount and show as kept from before; change them on the purchase.

## Settings, data, and backups

### Settings page

Settings has sections for Look, Work, Bedtime, Classes, Notes and recording, Discord, Connections, Budget (bank sync), and Feedback, and a search box. Under **Look**, pick a theme (gray, blue, amber, teal, or mono), which sets the accent and mark colors. Every window, menu, tooltip and corner card is solid dark whatever the theme, so nothing behind it shows through and it reads the same over any desktop. Under **Bedtime**, the reminder and check-in ticks save as soon as you click them; the times and routine steps keep their **Save** button.

### settings.json

Everything can also go in `%LOCALAPPDATA%\Waypoint\settings.json` (restart Waypoint after editing). What's saved on the Settings page is used over the file.

```json
{
  "calendarFeedUrl": "https://example.com/your-calendar.ics",
  "workCommuteMinutes": 15,
  "briefingTime": "07:30",
  "weeklyResetTime": "18:00",
  "schedule": {
    "termStart": "2026-09-14",
    "termEnd": "2026-12-18",
    "noClassDates": ["2026-10-16"],
    "firstWarningMinutes": 15,
    "meetings": [
      { "course": "CS 101", "room": "ABC 100", "days": ["Monday", "Wednesday"], "start": "13:00", "end": "14:20", "travelMinutes": 15 }
    ]
  },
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
    "botToken": "your bot token",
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
  }
}
```

The values shown are the defaults where there is one.

- **Classes**: once classes are saved in Settings, that list is used instead of the file's (it starts from the file's). `noClassDates` always comes from the file.
- **Bedtime**: each `Minutes` value counts back from bedtime, and `null` turns that reminder off. `routineSteps` adds your own checklist steps. `quietAfterWrapUp` holds purchase alerts, assignment nudges, and briefings until morning after the wrap-up, while class alerts, exams, and reminders you asked for still come through.

### Bank profiles

The CSV importers and bank sync know a bank for each of five parts: checking, a card whose exports have no type column, a card whose exports have one, a brokerage, and a payment app. Built in, these are example banks (Northwind Bank, Contoso Card, Lucerne Card, Fabrikam, and Tailspin Pay). To map them to your own bank's formats, copy [`bank-profiles.example.json`](bank-profiles.example.json) to `bank-profiles.json` next to `settings.json` (in `%LOCALAPPDATA%\Waypoint`), and set each one's account name, CSV headers, and statement wording. The wording settings include how checking purchases start and end in the checking export (`purchasePrefix` and `referenceSuffix`, regular expressions), how a transfer to savings reads in the checking export (`savingsDescriptors`), how a card's own export shows payments and the purchase date (`exportPaymentDescriptors` and `csvDateHeaders`), the rewards card export's DEBIT or CREDIT column (`typeColumn`), how the payment app's rows start in checking (`checkingDescriptors`), and the payment app's own export (`csvColumns` and `csvDoneStatuses`). Keys older copies used for alert emails (`senderDomains`, `balanceWording`, `alertSubject`, `receivedPattern`, `outgoingPattern`, `noteAfter`, `noteLabels`, `notNoteWords`) are ignored, so a file that still has them loads as before. `merchantNames` adds readable names for merchants, as pairs of statement text and the name to show, tried before the built-in ones. The example file explains each one. It's read at startup, and anything left out keeps its built-in value. With sync on, it's read again whenever it changes, and its text goes to the phone, so the phone's Budget names accounts, moves savings, and reads a bank file picked on the phone (**Import card or bank CSV...** in its + menu) the same way. Until it has, the phone reads bank files with the built-in example banks. The file here stays the one to edit: nothing from the phone is written to it. The names are the account names purchases are kept under, so keep them the same as your accounts in Waypoint. `bank-profiles.json` is in `.gitignore`.

### Data and backups

Data lives in `%LOCALAPPDATA%\Waypoint`. Waypoint backs up the database once a day into its `backups` folder and keeps 14 days. **Back up now**, **Restore a backup...**, and **Export notes...** are in the tray menu. A restore saves the current data first, so a wrong pick can be undone. This didn't help notes are in the database, so backups keep them, and Export notes also writes them to `Feedback.txt`. Problems are shown in plain words, with the details in `errors.log` in the data folder.

### Environment variables

| Variable | Does |
| --- | --- |
| `WAYPOINT_DATA_DIR` | Use a different data folder. A copy with its own folder runs beside the installed one. |
| `WAYPOINT_TRIAL=1` | With its own data folder, a rehearsal: notes stay in that folder, the start-with-Windows entry is left alone, and no reminders, alerts, Discord, email, calendar, bank sync, or record offers start. Settings says "Trial run: alerts and connections are off." |
| `WAYPOINT_TRIAL_ALERTS=1` | In a trial run, turns reminders and alerts back on, and nothing else |
| `WAYPOINT_REDUCE_MOTION=1` | Turns off Waypoint's animations, as Windows' Animation effects being off does |

## Server mode (retired)

Earlier versions could run Waypoint on an always-on Linux server, with the PC as a client of it. That has been retired: Waypoint keeps its data on the PC, and the phone syncs with the PC directly (see `docs/sync-design.md`). A PC whose `settings.json` still says `"mode": "Server"` starts on its own database and says once: "Server mode has been retired; Waypoint now keeps your data on this PC. Pair your phone from Settings to sync." The old `"server"` part of `settings.json` is otherwise ignored, and nothing in the data folder is deleted. Files left from server mode, such as `server.token`, `server-reads.json`, `server-queue.json` and `server-notes.json`, can be deleted by hand once anything still wanted from them has been copied out.

## Phone apps

Both phone apps keep everything on the phone in a local SQLite database, with no account and no AI. They have the same pages, a bottom bar (Home, To do, Week, Budget, and More), and the same look: five backgrounds (Black, Graphite, Midnight, Light and Sepia) and five accents, picked in Settings, Look. **More** opens a sheet with Waiting on, Bedtime, Lists, Notes, History, Settings, and Find. Both sync with the PC (see `docs/sync-design.md`). To pair, open **Pair a phone** on the PC and either scan its QR code or type its code on the phone. The phone then finds the PC on your Wi-Fi, and trusts only that PC's certificate. The code that's shared between them is in `android/shared`, and each phone app draws its own screens.

### Android

`android/app` is the native Android app. It runs on the shared Kotlin module `android/shared` for To do, lists, notes, Waiting on, History, Find, Week and the calendar, filters, the evening and bedtime, Budget, and sync. What's Android-only stays in `android/app`: the screens, alarms and notifications, the Up next widget, the Quick Settings tile and share target, and backups. Its only network use is sync with the PC you paired and the calendar links you give it.

- **Pages**: Home, To do, Week, Budget, and More (Waiting on, Bedtime, Lists, Notes, History, Settings, Find). The bullets below are about To do.
- **To do**, grouped as on the PC: No date, Overdue, Today, Tomorrow, then weekdays and dates. The big checkbox finishes an item, and done items stay crossed out until Hide done hides them.
- **Quick capture** at the bottom reads the day, time and repeat on the phone: "call mom at 4", "tomorrow 3pm", "11/14", "2026-11-14", "every monday", "daily at 8", "1st of each month", "in 20 minutes", and "keep reminding me".
- **Add and edit** with Task, Deadline, Reminder, Event and Exam, a repeat, "Remind me", and "keep reminding me until done".
- **Item actions**: Done, Reschedule, Rename, Stop reminders, Copy and Delete, each with Undo.
- **Reminders** are real notifications with Done and Not now. They're set with exact alarms when allowed, come back after a restart or a time zone change, and a missed one still goes out.

Home, To do, Week and Budget, from the emulator with the debug build's made-up data:

| Home | To do | Week | Budget |
| --- | --- | --- | --- |
| <img src="docs/images/android-home.png" width="200" alt="Home"> | <img src="docs/images/android-todo.png" width="200" alt="To do"> | <img src="docs/images/android-week.png" width="200" alt="Week"> | <img src="docs/images/android-budget.png" width="200" alt="Budget"> |

Home on the Light and Sepia backgrounds, picked in Settings, Look (Black, Graphite and Midnight are the others):

| Light | Sepia |
| --- | --- |
| <img src="docs/images/android-home-light.png" width="200" alt="Home on Light"> | <img src="docs/images/android-home-sepia.png" width="200" alt="Home on Sepia"> |

Build it with Android Studio's JDK (the system Java may be too new):

```bash
cd android
JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew assembleDebug testDebugUnitTest
JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew connectedDebugAndroidTest   # with a device or emulator running
```

`android/CONTRIBUTING-android.md` says what lives where and how to run each set of tests.

### iPhone

`android/composeApp` and `android/iosApp` are the iPhone app. It has every page, local notifications for reminders, calendar events and bedtime (iOS keeps at most 64 waiting, so the soonest are set and the rest are refilled when the app opens), sync with the PC (found with Bonjour over IPv4, with the PC's certificate pinned), and VoiceOver, larger text and Reduce Motion support. The first time it looks for the PC, iOS asks about Local Network. Pair with your PC asks when it opens, and a sync waits for the answer. If Local Network is off for Waypoint, the app says where to turn it on. `docs/ios.md` has the details, the few things still missing, and the rules for iPhone code (for one: never pass a Kotlin string to `NSLog`, use `appLog`).

Home, To do, Week and Budget, from the simulator run in CI, with made-up data:

| Home | To do | Week | Budget |
| --- | --- | --- | --- |
| <img src="docs/images/iphone-home.png" width="200" alt="Home"> | <img src="docs/images/iphone-todo.png" width="200" alt="To do"> | <img src="docs/images/iphone-week.png" width="200" alt="Week"> | <img src="docs/images/iphone-budget.png" width="200" alt="Budget"> |

Apple's tools only run on a Mac, so GitHub Actions builds it, unsigned. To get it:

1. On GitHub, open the repo's **Actions** tab and choose the **iOS** workflow.
2. Open the newest run with a green tick, or start one with **Run workflow**.
3. Under **Artifacts**, download **Waypoint-ipa** (a zip that holds `Waypoint.ipa`). **iphone-screenshots** has pictures of the pages from the simulator run.
4. Install `Waypoint.ipa` on the iPhone with [SideStore](https://sidestore.io), which signs it with your own free Apple ID. `docs/ios.md` has the one-time setup from Windows.

Free Apple IDs sign for 7 days, and SideStore refreshes the app before then. Artifacts are deleted after 30 days.

## Project layout

| Path | What's there |
| --- | --- |
| `src/Waypoint.Core` | Database, capture flow, and Claude sorter |
| `src/Waypoint.App` | WPF tray app and windows |
| `tests/Waypoint.Core.Tests` | Core library tests |
| `tests/Waypoint.App.Tests` | In-process WPF tests, with no real input |
| `android` | The phone apps: `app` (Android), `shared` (code both phones use), `composeApp` and `iosApp` (iPhone), with their tests |
| `assets/icon` | `waypoint.svg`, the one source for the PC and Android icons. `dotnet run --project tools/IconGen` makes them from it |
| `tools/IconGen` | Draws the icon PNG and ICO files and writes the Android icon drawables from the SVG |

Run the tests with `dotnet test`.
