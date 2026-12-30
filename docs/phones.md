# Waypoint on your phone

There's an Android app and an iPhone app. Both have every page, keep everything on the phone, and have no Waypoint account and no AI. They work on their own, and can also sync straight with the PC over your Wi-Fi.

- [Installing on Android](#installing-on-android)
- [Installing on iPhone](#installing-on-iphone)
- [Getting around](#getting-around)
- [The pages](#the-pages)
- [Reminders and notifications](#reminders-and-notifications)
- [Widgets and shortcuts](#widgets-and-shortcuts)
- [Sync with the PC](#sync-with-the-pc)
- [Backups](#backups)
  - [Google and Apple backups](#google-and-apple-backups)
- [iPhone limits](#iphone-limits)

## Installing on Android

There's no store listing yet, so build the app from the repo. The phone needs Android 8.0 or newer.

First get the code: on GitHub choose **Code**, then **Download ZIP**, and unzip it (or clone it with git).

1. **Install [Android Studio](https://developer.android.com/studio).** It brings the Android SDK and the JDK the build uses (the system Java may be too new).
2. **Tell the build where the SDK is.** Open the `android` folder in Android Studio once and let it finish syncing: it writes `android/local.properties` for you. Or make that file yourself with one line, `sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk` (where Android Studio puts the SDK unless you chose another folder), or set the `ANDROID_HOME` environment variable to that folder. Without one of these the build stops with "SDK location not found".
3. **Plug in the phone** with USB debugging on. To turn that on, open the phone's Settings, **About phone**, and tap **Build number** seven times. Then turn on **USB debugging** under **Developer options**, and allow your computer when the phone asks.
4. **Build and install.** Run this in the `android` folder. The first build downloads a lot and takes a while.

   In PowerShell:

   ```powershell
   cd android
   $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
   .\gradlew installDebug
   ```

   In Git Bash:

   ```bash
   cd android
   JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew installDebug
   ```

Or run `assembleDebug` the same way and copy `android/app/build/outputs/apk/debug/app-debug.apk` to the phone, then open it there and allow installing when Android asks. More in [development.md](development.md#android).

The debug build is the quick way to try the app. To use it every day, make a [signed release build](development.md#a-signed-release-build) with a key of your own: it has none of the debug build's test parts, and any of your computers with the key can update it.

## Installing on iPhone

Apple's tools only run on a Mac, so GitHub Actions builds the app as an unsigned `Waypoint.ipa`, and [SideStore](https://sidestore.io) installs it with your own free Apple ID. No Mac is needed. The iPhone needs iOS 16 or newer.

### Getting the .ipa

1. Sign in to GitHub. Downloading a build needs an account; a free one is enough.
2. Open the repo's **Actions** tab and choose the **iOS** workflow.
3. Open the newest run with a green tick.
4. Under **Artifacts**, download **Waypoint-ipa** and unzip it to get `Waypoint.ipa`.
5. Copy it to the iPhone, for example through iCloud Drive or by saving it to Files from a browser on the phone.

GitHub deletes artifacts after 30 days, and a new one is only built when the phone code changes, so the newest run's artifact may say **Expired**. Then build your own:

- **If the repo is yours** (you can push to it), open the **iOS** workflow and choose **Run workflow**.
- **Otherwise**, fork the repo on GitHub, open your fork's **Actions** tab and turn workflows on when it asks, then choose the **iOS** workflow and **Run workflow**. The build takes a while. Download **Waypoint-ipa** from that run in your fork.

### Setting up SideStore from Windows (once)

SideStore signs apps with your Apple ID and refreshes them on the phone, so after this you don't need the PC.

1. **Install iTunes from Apple's website**, not the Microsoft Store. It brings the USB driver Windows needs to talk to the iPhone.
2. **Connect the iPhone by USB**, unlock it, and tap **Trust**.
3. **Run iloader**, SideStore's installer for Windows, from the SideStore website or its GitHub releases. Sign in with an Apple ID (a spare free one works). It installs SideStore and the pairing file SideStore needs.
4. **Turn on Developer Mode**: **Settings → Privacy & Security → Developer Mode**. The phone restarts; confirm afterwards.
5. **Trust the developer profile** if iOS asks: **Settings → General → VPN & Device Management**.
6. **Install LocalDevVPN** from the App Store and keep it on whenever SideStore installs or refreshes apps.

### Installing Waypoint

1. Turn on LocalDevVPN.
2. Open SideStore, go to **My Apps**, tap **+**, and pick `Waypoint.ipa`.
3. When SideStore asks about app extensions, choose **Keep All**, or the [widget](#widgets-and-shortcuts) is removed.

To update, install a newer `Waypoint.ipa` the same way. SideStore may add a suffix to the bundle id when it signs the app; that's normal.

## Getting around

The bottom bar has icons for **Home**, **To do**, **Week**, **Budget**, and **More**. A page's name shows briefly when you tap its icon or slide along the bar, and you can swipe between the first four pages. A small red dot on Budget means a payment needs an answer. **More** opens a sheet with Find, Waiting on, Bedtime, Lists, Notes, History, and Settings, with counts beside them. On the iPhone, a swipe in from the left edge goes back from a page with ←, and closes an open sheet or More.

**The keyboard on the iPhone**: while it's up the bottom bar steps aside, and a strip over the keyboard has **Done**, which puts it away. That's the only key for it on the number pads. A tap beside the box does the same, and so does the keyboard's own Done or Search key. A box that takes one line after another (quick capture, a list's Add, a step) keeps the keyboard up while you add; press its key on the empty box, or Done, when you're finished. **Save** on Bedtime and in Settings puts the keyboard away too, so what it says back isn't under it. Find opens with the keyboard up, so it has **←** back to the page you came from.

**Home** opens first: a greeting, what's left today and anything overdue, the next class, shift, or timed item (with "leave by" when it has one), Up next for the coming week, Money, Tonight on nights before an early start, Shopping, and the latest note.

**Look**: five backgrounds (Black, Graphite, Midnight, Light, and Sepia) and five accents, under Settings, Look. The pick syncs with the PC and the other phone. **Text size** is there too (Small, Normal, Large, or Extra large): it multiplies the phone's own text size, and each device keeps its own. On the iPhone the two together stop at twice the usual size. The iPhone widget stays one size.

Both apps work with TalkBack or VoiceOver and larger text. With VoiceOver, an open sheet is read before the page under it, and the two-finger scrub closes it. Both also follow the system's reduced-motion setting.

## The pages

The pages work like the PC's, with the same words.

- **To do** groups items by day: Overdue, Today, Tomorrow, the weekdays, later dates, and No date. The date at the top and the groups move on at midnight, and are right when the app comes back to the front the next day; Week moves on to the new week the same way when it was left on this week. The box beside a row checks it off, done items stay crossed out until **Hide done**, and every change has Undo. Checking off something that repeats moves it to its next date. On Android one that nobody checks off moves on by itself when its reminder comes at its time, or, with only an early **Remind me** such as the day before, once its day is over. A wait stays off the list until its follow-up day. Calendar events are rows here too, as on the PC: an all-day event of several days is one row under Today until its last day, and a deadline you haven't checked off stays under Overdue for 30 days. An event's ⋯ has **What is this?**, **Hide this series**, and **Remind me before**. The iPhone's events are the PC's, which come through sync, and those of any link you add on the iPhone itself; one from a link only an Android phone reads isn't on it. **+** adds an item with every choice on one form: type, date, time (and end, for an event), repeat and how often, Remind me, and Keep reminding me until done. **Edit** in a row's ⋯ opens the same form for an item you have, with its steps. On both phones To do has filters and search at the top, press and hold selects several rows to finish, move or delete together, and a row's ⋯ has **Reschedule**, **Move to filter**, **Stop reminders**, **Show full text** and **Copy title**. The filter you pick is the one Week shows.
- **Medicine**: **Mark as a dose** in a repeating row's ⋯ makes it a dose, and checking its box is **Took it**, kept once for its day. Just after midnight, with tonight's dose still ahead, Took it counts for last night's, and pressing it again changes nothing. Less than six hours before a dose due just after midnight (a 12:30 AM pill taken at 11:50 PM), it counts for that one, so its reminder doesn't follow, and the bar says which dose it was for. It has no Undo on the bar; unchecking it in History takes it back. Each missed day goes to History as Past, even when the phone was off, and a day already marked taken on another device isn't asked about again. If a paired device in a later time zone reaches midnight first, the day reads Past there, and this phone still asks at the dose's time: Took it or Skip then replaces the Past, for that day. Ask "did I take my meds?" in the box at the bottom for what was marked; a mark made after midnight for last night's dose is named as yesterday's, and one made early for a dose due just after midnight as tomorrow's. The PC's rules are in [pc.md](pc.md#medicine-reminders).
- **Start**, on Android: the top of To do suggests one thing to start, with **Start**, **Not now**, and a short line saying why, as on the PC. As on the PC too, both phones leave that card out during the bedtime wind-down. Under it are **Start** (on the most pressing thing, when nothing is suggested), **I have 15 minutes**, **Low energy**, and **Save my spot**. Starting opens a card with one tiny action and nothing else to decide: **Did it** brings the next one (the task's own steps first, each checked off as you go), **Make it smaller** puts a smaller action in front of it, **Pause** keeps your place for **Pick up where I left off**, and **End** stops with nothing marked done. Once the first action is done, the card has **Try 2 minutes**: the phone checks in once when they're up ("Two minutes are up"), and you can keep going or stop there. While a session is going, the top of To do has its card, with what to do now and **Open** to go back to it. A paused one waits on its task's row: **Pick up where I left off** in the row's ⋯, which also has **Start now** and **Start with a tiny step** for any open row. A session left alone for half a day, or overnight, pauses itself with your place kept. It's all worked out on the phone, so it works offline.
- **Start**, on the iPhone: the top of To do has the same suggestion, with **Start**, **Not now**, and why, and under it **Start**, **I have 15 minutes**, **Low energy**, and **Save my spot**. What it picks follows the same rules as Android and the PC: something waiting on someone is left alone until its follow-up day, and while a class, a work shift or an appointment is on, from the time to set off, the card says until when instead. A row's ⋯ has **Start now** and **Start with a tiny step**. Starting opens no other page: the session's card sits on Home and at the top of To do, over the suggestion, with the one thing to do and **Did it**, **Make it smaller**, **Try 2 minutes** (once the first action is done), **Pause**, and **End**, which work as on Android. A paused one stays on the card with **Pick up where I left off**, and the suggestion leaves its task alone for 15 minutes. After **Try 2 minutes**, the iPhone sends "Two minutes are up" as a notification when they're up, whether Waypoint is open or not, and the card says it too. A tap on it opens To do. **Pause**, **End**, or finishing before then takes it back, and one already in the phone's list leaves it when the session is over. Like Android's and the PC's, it isn't held for the night. A session started on the iPhone shows on the PC after a sync, and the other way round.
- **Quick capture** at the bottom reads the day, time, kind, and repeat on the phone: "call mom at 4", "Dentist Friday at 3pm", "meeting 2-3pm tomorrow" (set for its start), "party saturday night at 9", "friday next week", "two weeks from today", "11/14", "every monday", "every other friday", "daily at 8", "1st of each month", "in 20 minutes", "keep reminding me". A line with a day it can't work out, such as "lunch next week at noon", or a repeat it can't hold, such as "the first monday of each month", stays in the box with a hint, so nothing is set for the wrong day. Several things in one line, such as "dentist friday 3pm and gym saturday at 9am" or "meds at 8am and 8pm", are added one by one when each says its own day or time, as on the PC, and one Undo takes them all back. When the phone can't tell them apart, as in "gym at 8am and lunch at 12 on friday", it adds one item with the first thing's own day and time, keeps the whole line on it, and says it may be more than one thing. "Thanks" or "please" at the end isn't part of the title. "By eod friday" and "before friday" make a deadline, and "don't forget to" makes a reminder, as "remind me to" does. More days than one item holds, such as "gym mon wed fri at 7am" or "call jo monday or tuesday", stay in the box with a hint, and so does a run of days such as "mon to fri". "End of day" with no day is today, and "before noon" or "before 5pm friday" is set for that time. "Buy milk", "add milk to shopping" and "add socks to packing" (Shopping, or a list you already have) go on the list instead, with Undo. "I want headphones for $80", written that way, goes on Budget's [wait list](budget.md#wait-list), with Undo.
- **Week** shows the week as time blocks, with the same filters as To do. Swipe to change week. Tap a block to mark it done or edit it, or, on a calendar event, set **What is this?**, **Hide this series**, or **Remind me before**, which sync to every device.
- **Save my spot** keeps where you stopped, the next step, links, and loose thoughts for a project, on both phones: in the row under the suggestion on To do, and in tonight's list during the wind-down. The project fills in from the task you're working on. Saved with no next step, it asks for one, for up to an hour. **Saved spots** on Notes lists them, newest first.
- **Budget** has the PC's sections (Overview, Balances, Purchases, Until payday, Spending review, Monthly summary, and Waiting purchases), the **+** forms, "Can I afford this?", the [payment app questions](budget.md#payment-app-money), and **Import card or bank CSV...** for a file on the phone. The phones never talk to a bank: bank rows come from the PC through sync. An amount can be typed with a point or a comma before the cents ("12.50" or "12,50"), which is what a number pad offers where the region writes decimals with a comma; the same goes for hourly pay and Hours of sleep. An amount that could be two, such as "1,250" (one thousand two hundred and fifty, or one and a quarter), isn't guessed: the form says both and how to type each, and saves nothing until it's clear.
- **Waiting on** lists every wait, follow-ups first, with Copy follow-up draft, Still waiting, and Not waiting anymore.
- **Lists** has Shopping first, then your lists in their order. Check off, edit, drag to reorder, and **Start over**.
- **Notes** has folders (nested), search, and an editor with the same Markdown formatting as the PC. Notes save as you type. If a note you have open changes on the PC meanwhile, nothing is lost: when you then type in it, the PC's version is kept beside it as a note ending "(edited elsewhere)". The iPhone keyboard's curly quotes go in straight in titles and search boxes, so the same words are found on every device. In a note they stay curly, except in code and in Show Markdown.
- **History**, with its views and search; unchecking a row puts the item back.
- **Find** searches To do, calendar events, lists, notes, History, and purchases at once. A To do item opens in Edit. A calendar event is found once: under To do when To do lists it now, and otherwise under **Week** as its next time, so a weekly class is one line. Tapping one opens Week on its day.
- **Bedtime** shows tonight's bed time and wind-down list, with Save my spot, Not now, and Skip tonight (the last two for this phone only), and holds the bedtime settings. **Bedtime reminders** there turns every bedtime notification off or on, on the PC and paired phones too. It only ever sends notifications; nothing is locked. An iPhone sets its notifications ahead, so when the switch is turned off on another device, it takes effect there once Waypoint has synced on that iPhone.
- **Settings** has Look, Work hours, Bedtime, Morning and Sunday summaries, Checking minimum and cushion, Sync, Backup, and About. Both have **Calendar links**: turn on **Read calendar links**, paste a link (a `webcal://` one works), and the phone reads it straight away and then every hour at most, when the app opens or the phone lets it work in the background. Settings only ever shows a link's host, how the last read went, and whether some times may be off because the calendar uses a time zone Waypoint doesn't know. If a calendar suddenly comes back empty, its events stay until a second read says the same. Each calendar has **Options** (Usually, Minutes to get there, Reminders from this calendar, Time to leave, and on the iPhone its name), **Refresh now**, and **Delete** with Undo. **Usually** set to **Work shift** makes it a work calendar, whose shifts [count toward estimated pay](budget.md#pay-and-can-i-afford-this); the choice syncs, but Android counts only the calendars whose link it has, so its estimate can be lower or higher than the PC's until you paste the link there too. A link stays on the phone it was pasted into: it doesn't sync, and isn't in any backup. Both have the **regular schedule** too: **Add to your schedule**, and **Edit** or **Delete** (with **Undo**) on each entry. Android adds Feedback. The iPhone also gets the calendars your PC reads through sync, and has a Time to leave section.

## Reminders and notifications

- **Android**: reminders are real notifications with **Done** and **Not now**. One for a task, deadline, or exam that doesn't repeat starts with **Start**, which opens the Start card on it, and has **10 more minutes** (once) and **Skip** in place of Not now. They're set with exact alarms when allowed, come back after a restart or a time zone change, and a missed one still goes out. To do and Home ask once whether to allow notifications and exact alarms, and a reinstalled or new phone asks again.
- **Doses**, on both: **Took it**, **Not now** (back once, ten minutes later; pressed just past midnight on last night's card, up to six hours after the dose was due, it still comes back once, for that night, and leaves tonight's alone), and **Skip**, which lets that day go.
- **Not now**, on both: a plain reminder comes back once, ten minutes later, with no Not now the second time. One set to keep reminding comes back at its own rhythm.
- **Morning summary**, on both, at 7:30: the day's classes, from your regular schedule and your calendars (one that both have is listed once, as the calendar has it that day, and not on a day the calendar canceled it), what else it has that day ("Also on your schedule", as on the PC), what's scheduled and due today and tomorrow, with the appointments, events, exams and deadlines from your calendars that To do lists (a calendar's work shifts aren't listed, as on the PC), **safe to spend** (with balances you haven't updated lately), a study window when an exam or deadline is near, and what the budget needs attention for. The **Sunday summary**, at 6 PM, has the week ahead, what the budget needs attention for, and the first two lines of the spending review. The iPhone sets them up to three days ahead and works them out again each time it refills. If one goes out on figures from an earlier day, it says which: "(as of Dec 24)".
- **Waiting purchases**, on both: when a wait is over, "Wait's over" says what it was, why you wanted it, and its price, with **Bought it** and **Let it go**, which work without opening the app. It's said once across the PC and your phones, and goes away once it's answered on any of them. In a quiet night it waits for the morning. A tap opens Budget at Waiting purchases.
- **Payment app money**, on both: when a payment comes in from the PC through sync, one notification asks what it was, and a tap opens the question on Budget. It has no buttons, since "paid me back" needs you to pick what for. It's asked once on each phone and goes away once it's answered anywhere. Payments from before you had this, over two weeks old, or read from a file on that phone aren't asked about, and a pile that comes at once asks about the newest three; Budget lists them all.
- **Pay calendar**, on both: about a month before the pay dates you gave the PC run out, one notification says so, in the day. Whichever device says it first is the only one, once they've synced.
- **iPhone**: reminders, calendar events, bedtime, the morning and Sunday summaries, Budget's, and a session's two-minute check-in are local notifications. Those with buttons have the same ones, which work without opening the app. To do, Home and Settings ask whether to allow them. Skip means not now: Home and Settings keep a button that asks. iOS keeps at most 64 waiting, so the soonest are set and the rest are refilled when the app opens or in background refresh. Budget's take only the places reminders leave free. A session's check-in is counted like a reminder: it's two minutes away, so when all 64 are taken it's the reminder furthest off that waits for the next refill, never a sooner one. A dose's next seven days are set ahead, and always its next one when it comes less often, so a missed day, or a few days without opening Waypoint, doesn't stop the next one. They'd run out after that, so while a dose is set ahead a note, "Open Waypoint to keep reminders coming.", is set for the day before the last of them. Each time the app opens or refills it moves on with them, so it's only seen after about six days away. It takes one of the 64 places.
- **When notifications are off**, on both: nothing from Waypoint shows on the phone, not reminders, doses, calendar events, bedtime or the summaries. A new phone starts out that way until you answer **Allow** (Android 13 or later, and the iPhone). Home and Settings say so for as long as they are, with a button that turns them on or opens the phone's settings. Reminders that come due meanwhile are kept. Once notifications are back, up to three still current (from the last two hours, or a dose for today) get a card each, and one note names the rest. The iPhone only notices when Waypoint is opened, so there it's the reminders since then. On Android, "Two minutes are up" after **Try 2 minutes** waits too: it's said once notifications are back, unless that's more than half an hour later, and the session card says it meanwhile. On the iPhone it isn't set while notifications are off; the session card says it.
- **Time to leave**, on both: for a class, exam, or appointment with minutes to get there, a heads-up 15 minutes before it's time to leave, then "Time to leave". Work shifts never get one.

Budget's notifications have amounts in them, and so do the summaries. What a locked screen shows is your phone's own setting: **Sensitive notifications** on Android, **Show Previews** on the iPhone.

When an Android phone is paired and you're at the PC, a reminder that comes due shows on the PC and the phone stays quiet. If it's still unanswered there after 2 hours, or 15 minutes for a dose, the phone rings. A dose's card on the PC is for the day the phone's reminder was for, so one that comes late, or after midnight, never uses up the next day's. A dose already marked taken or skipped for that day isn't asked about again: the PC shows no card, and the phone's own goes once it has synced or you mark it from To do, while a card for another day of the same dose stays. A waiting purchase does the same. An iPhone's notifications are set ahead, so it can't ask the PC first and shows them either way.

## Widgets and shortcuts

- **Up next widget**, on both: the next few open items with their day and time, marked like To do. Its boxes check items off: on Android at once, and on the iPhone (iOS 17 or later, on the home screen) the row is crossed out and marked done when Waypoint next opens or refreshes in the background, so a reminder for it can still come until then. Tap the box again to take the check back. Tapping anywhere else on the iPhone widget opens Waypoint. It lists the calendar events To do lists too, each once. On the iPhone it comes in small and medium for the home screen and as a lock screen rectangle; add it from the widget gallery. It needs SideStore's **Keep All**; without it the widget says this install can't share Up next.
- **Sharing to Waypoint**, on the iPhone: choose **Waypoint** in another app's share sheet (under **More** the first time) to add the text or link to To do. It says **Added to To do**, and the task is there when you next open Waypoint, as plain words with no date read out of them. It needs SideStore's **Keep All** too.
- **Android** also has a Quick Settings tile and a share target, both of which put text in To do's capture box. If you were in the middle of **Save my spot**, what you typed is there when you open it again.

## Sync with the PC

On the PC, open **Pair a phone** (Settings, Sync). On the phone, open **Settings, Sync with your PC**, then scan the QR code or type the code shown. The phone then finds the PC on your Wi-Fi and trusts only that PC's certificate. If Windows asks whether Waypoint can use your network, choose **Allow access**, with **Private networks** ticked. If the phone can't reach the PC, the pairing window says what's in the way.

- The phone and PC talk only to each other, encrypted. Sync never goes through an account or anyone else's server. The phone's own backup is separate: see [Google and Apple backups](#google-and-apple-backups).
- The PC needs Waypoint open and reachable: the same Wi-Fi, or a private network you set up yourself.
- If a setting is set one way on the phone and another on the PC when you pair, such as your pay rate, class times, bedtime, budget or the look, the phone asks **Which settings do you want to keep?** Choose **Your PC's settings** or **This phone's settings**. A setting only one of them has is kept either way. Everything else, such as your To do list, notes and lists, is kept from both. Until you answer, those settings stay as they are on each, and the question waits under **Settings, Sync with your PC**. A new phone with nothing set isn't asked: it takes the PC's settings.
- The phone syncs when the app opens or comes back, a few seconds after a change, and in the background (on the iPhone, when iOS allows).
- On the PC, each phone's row under Sync says when it last synced. If a sync is cut off partway, such as when the phone leaves the Wi-Fi, the row keeps the time of the last sync that finished and says the latest one didn't finish. Nothing is lost: it starts again next time.
- **Stop syncing** asks first and keeps everything on both devices. On the PC, **Start over** under Sync makes every phone pair again, without deleting anything.
- **Scan the code** is the only thing that uses the camera, and the phone asks to allow it the first time you tap it. The code is read on the phone, by Waypoint itself on Android and by iOS on the iPhone, and no picture is saved or sent. If you said no, or the phone has no camera, type the code instead; on Android, **Open settings** appears if Android won't ask again.
- On the iPhone, the first look for the PC brings up iOS's **Local Network** question. If the answer was no, turn it on in iPhone Settings under Waypoint; the app says so when it can't reach the PC.
- On both phones, Waypoint goes online only for sync with the PC you paired and the calendar links you give it.

How sync works is in [design/sync-design.md](design/sync-design.md).

## Backups

**Settings, Backup** on either phone:

- **Back up now** saves a copy of everything where you pick (Downloads, a drive folder, or Files). Waypoint never sends it anywhere itself.
- **Keep a daily copy on this phone** keeps the newest 14. On the iPhone the day's copy is made when the app is first opened or brought back to the front that day, or when iOS refreshes it in the background. If the last one couldn't be made, as on a full phone, a line under the switch says so until one is. They go if the app is uninstalled, so keep one somewhere else too.
- **Restore** saves how things are now under Copies first, so you can switch back, and keeps the phone paired. On a paired phone, what the backup holds is put back on your PC and other phones too. Nothing is deleted from them: anything added since the backup comes back to this phone at the next sync. On a phone that isn't paired (not yet, or after **Stop syncing**), nothing else changes, and when you pair it later the newer change wins, so an old backup doesn't undo what you did since. If the phone's own data is damaged, Restore still works: the damaged data is kept aside for two weeks, and the restore finishes the next time Waypoint starts.
- **If Android finds the data damaged** at any other time, it deletes it and Waypoint starts empty. Waypoint keeps the damaged data aside for two weeks first, tells you once, and keeps the daily copies from before it until you restore one. A paired phone gets back everything that had synced at its next sync.

Both phones write the same file, so a backup moves between Android and iPhone. A PC backup can't be restored on a phone yet. The file format is in [android/docs/backup-format.md](../android/docs/backup-format.md).

### Google and Apple backups

Waypoint doesn't send your data to an account, but the phone's own backup can include it, so a lost phone doesn't mean lost lists.

**Android.** If Google's backup is on, Android copies Waypoint's data to your Google account by itself, up to 25 MB.

- **What goes**: the database (To do, lists, notes, Budget, bedtime, and calendar events) and the app's settings. The daily copies stay on the phone: with them the backup could pass Google's 25 MB, and then nothing would be backed up.
- **What never goes**: calendar links, the PC's bank profiles, and the keys that pair the phone with the PC. A restored phone asks for the links again and has to be paired again.
- **Only encrypted with your screen lock**: without a PIN, pattern, or password on the phone, nothing is sent. Android 8 can't promise that, so nothing is sent there either.
- **To turn it off**: in the phone's Settings, search for **Backup** (usually under **System** or **Google**) and turn off backup to Google. This is for the whole phone. Your Google account's backups can be deleted in Google Drive, under **Storage, Backups**.

Copying straight from an old phone to a new one while setting it up takes the same things, with or without Google's backup, and on Android 12 and later the daily copies too.

**iPhone.** An iCloud or computer backup of the iPhone includes the same data as on Android, again without the calendar links, pairing keys and bank profiles.

- **iCloud**: Apple encrypts the backup, but holds a key to it unless you turn on **Advanced Data Protection**. To leave Waypoint out, open iPhone **Settings, your name, iCloud, Storage, Backups**, pick this iPhone, and turn Waypoint off. To stop all of it, turn off **iCloud Backup**.
- **A computer** (iTunes, Finder, or Apple Devices): the backup stays on that computer. Tick **Encrypt local backup** to protect it with a password.

## iPhone limits

- **7-day signing.** Apps signed with a free Apple ID stop opening after 7 days. SideStore refreshes them before then; open it now and then with LocalDevVPN on and tap **Refresh All**. If the app does expire, refresh it; your data stays.
- **3 apps per free Apple ID**, SideStore included. The widget and the share sheet's extension are a second and third App ID, and a free Apple ID can register 10 App IDs a week.
- **No push notifications or iCloud**, which need a paid developer account. Notifications are set ahead on the phone instead.
- **Background timing is iOS's.** A change made on the PC may wait until the app is next opened. With Background App Refresh off (or Low Power Mode), notifications are only refilled when the app opens. A repeating item moves to its next date when it's checked off, not when its reminder goes off. A dose moves on when its day is over.
- **Focus, Sleep, and Do Not Disturb hold reminders back.** They arrive without a sound or a banner. To hear them anyway, open the iPhone's Settings, Focus, choose the Focus, and add Waypoint under the apps it allows. Leave Waypoint out of the Scheduled Summary, or its reminders wait for it.
- **Don't swipe Waypoint away in the app switcher.** iOS then stops refreshing it in the background until you open it again, so changes from the PC wait.
- **Not on the iPhone yet**:
  - To do: the setup card, and **This didn't help** in a row's ⋯.
  - Settings: **Check these** and Feedback. Change those on the PC or Android.
  - Notes: the rows for your lists.
  - Boxes on the widget on iOS 16.
