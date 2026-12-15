# The iPhone app

The iPhone app is at an early stage. It has five real pages, **Home**, **To do**, **Week**, **Lists** and **Notes**, kept in the same database the Android app uses. Waypoint's other pages are in its navigation already and say they aren't on the iPhone yet; their features will move over bit by bit.

## Getting around

The iPhone uses the approved B layout:

- **The bottom bar**: Home, To do, Week, Budget and More, each an icon over a small label. The page showing is white, raised a little, with a short white line under it; the others are grey. Budget gets a small round red dot when a payment needs an answer; the iPhone has no budget yet, so it never shows. The bar sits above the home indicator, and steps aside for the keyboard and for an open list or note, which have their own ←.
- **More** lifts a sheet above the bar, over a dimmed page: "More" with Find (the magnifier) at its right, then Plan (Waiting on, Bedtime), Keep (Lists, Notes, History), a rule, and Settings. Lists and Notes show how many things are left and how many notes there are. While the sheet is up, More is the lit button; a tap on the dimmed page closes it.
- **Home** opens first: "Home" and today's date, a greeting for the time of day, "2 left today  ·  nothing overdue", the figures strip (left today, and the next thing today at a time; no money figure), Up next (the next three open items, marked and checkable as on To do), then Shopping (or the lists with something left) and the latest note when there are any. Each heading's link ("To do ›", "Lists ›", "Notes ›") and each row opens its page, list or note.
- **Not on the iPhone yet**: Budget, Waiting on, Bedtime, History, Find and Settings open a plain page with their name and "… isn't on the iPhone yet. It's coming." No made-up figures.
- **Motion** is calm and short (150 to 250 ms, decelerating, no bounce): pages crossfade, the bar's lit button rises and its line grows, More's sheet slides up over a fading scrim, an open list or note (and a folder's notes) slides in from the right and back out on ←, rows fade in and out and slide into place as they're added, checked off, hidden or deleted, and the Undo bar opens and closes smoothly.

## To do on the iPhone

- The top bar has "To do" and today's date. Under the Light "Up next" title, the figures strip shows how many open items are due today and the next one today at a time ("2:30 PM, next: Study group"). The iPhone has no budget yet, so it has no money figure.
- Lists open items by day, as on Android, each day a panel under its heading: Overdue, Today, Tomorrow, the weekdays, later dates, then No date. Each day lists what happens at a time (Scheduled) before what's to do. Done items stay crossed out until the day after, and Hide done hides them.
- The box at the bottom reads a typed line as Android does, with the same shared code (QuickCapture): its day and time ("Dentist Friday at 3pm"), "remind me", repeats ("every monday") and its kind (Task, Reminder, Deadline, Exam). It gets the reminders Android would give it, and the bar says what was made ("Added Dentist to To do, for Fri, Dec 18 at 3:00 PM") with Undo. A line that looks like a date or time but can't be one shows a hint and stays in the box. A long line is titled by its first sentence and kept whole, as on Android.
- The box beside a row checks it off, and again puts it back. The ⋯ has Rename and Delete. Each change shows the Undo bar over the box at the bottom. A row due today or overdue has a red bar at its left edge and a SemiBold title, an exam in the next few days a white one; done rows are grey and crossed out.
- Checking off a repeating item moves it on to its next date with fresh reminders, by the same shared repeat rules Android uses, and History keeps what it had so Undo puts it back. A dose's box is still greyed out, since Took it is Android-only.
- Everything is saved in `waypoint.db` in the app's Documents folder, so it's still there after the app is closed.

The look follows the Android app: a black page with flat panels framed by thin rules, Light page titles, outlined square buttons (one filled Add per page at most), a white outline on whatever has focus, the same done box and marks. Selawik, the same font as Android and the PC, is bundled in composeApp (`composeResources/font`, with its OFL licence) and loaded through Compose Multiplatform's resources library (`components-resources`, same version as Compose Multiplatform). The framework is static, so its build step (`embedAndSignAppleFrameworkForXcode`, run by the Xcode pre-build script for Debug and Release alike) copies the `compose-resources` folder into the app bundle; nothing else is needed in `project.yml`.

## Week on the iPhone

- Laid out as the Android app's Week, drawn by the shared `WeekModel` and `WeekStore` (`io.github.dl4p1n.waypoint.week`): the week's dates as the Light title ("Dec 13 to 19"), Previous week, This week (only when another week shows) and Next week, then To do's filters (All, each calendar with its course groups one step in, Personal, your own), the line about items with no date (it opens To do), the day headers (today in white), the all-day strip, and the grid of hours: the regular schedule and classes, work shifts, calendar events and To do's timed items as blocks, reminders and deadlines as markers, free time lightly shaded with its length, "+N" for blocks that don't fit side by side, and a white line for now. The grid opens an hour before now.
- A tap on a block or strip card opens a sheet at the bottom with what it is and when: Mark done or Reopen for a typed item or a calendar deadline, exam, appointment or event (not a class or shift), and Open To do for a typed item. Done shows the Undo bar; a typed item goes through To do's own Done, so repeats and History work as on To do.
- A new week slides in from its side (a sideways swipe on the days turns it too), a new filter crossfades, and a block's bar and words fade to grey when it's done.
- The filter picked is remembered in NSUserDefaults (shared `KeyValues`) under Android's `todo_filter` key, 0 for All.
- The calendar rows come from the PC through sync; the iPhone reads no calendar links. Week needs the course code rule from `shared/calendar/runtime/rules.json` to tell a regular class from the same class in a calendar: `:composeApp:generateCalendarRules` writes that file word for word into a generated Kotlin constant (`CalendarRulesFile`) at build time, so there's no copy to keep in step and nothing to load from the bundle.
- Not on the iPhone yet: Android's What is this? and Remind me before on a calendar event, Edit on a regular schedule entry, and Home's "next" commitment figure.

## Lists on the iPhone

- The Lists page says how many lists and things are left, then "Your lists": Shopping first, then your own lists in their order, each with how much is left ("3 left", or "empty") and the first few things on it. A tap opens a list. The + at the top makes a new list and opens it. A list's ⋯ has Rename, Move up, Move down and Delete list; holding a list and dragging it moves it too.
- An open list has "← All lists", Start over (when something is checked) and its ⋯ (Rename, Delete list) at the top, then its name and "3 left of 4". The box beside an entry checks it off and again puts it back; a tap on the words changes them in place; its ⋯ has Move up, Move down and Delete, and holding and dragging moves it. Open entries ("Left") stay in a panel above checked ones ("Checked"). Add item sits at the bottom, and adding something already checked off puts it back on.
- Shopping is the open Shopping items, as on Android and the PC: checking one off is its Done, logged in History, and it leaves the list. Shopping keeps its name and the order things were added.
- Each change that can be taken back puts up the Undo bar at the bottom, with the Android app's words ("Checked off Bananas", "Deleted Hat", "Removed Packing", "Renamed to Trip", Start over's "Packing is ready. Start with: ..."). It stays for 10 seconds, or until ✕ or the next change, and it stays up when a list closes.

## Notes on the iPhone

- The Notes page shows how many notes and folders there are, a search box that finds notes in every place, and the Folders panel: All notes, the folders as a tree, then Unfiled, each with its count. The + at the top adds a note or a folder. A folder's ⋯ (at the top of its page) has Rename, Move folder into, New folder inside and Delete folder; deleting a folder with notes asks whether they go to Unfiled or the folder it's in, and notes are never deleted with a folder.
- A tap on a place opens its notes ("← Notes", New note and the folder's ⋯ at the top), newest first, each with its folder and first line under the title and its date on the right. The search box finds words in titles and text, in the folders inside the one showing too. A note's ⋯ has Move to folder (or New folder for this note, when there are no folders yet) and Delete note. New note there starts a new note in that folder.
- A note opens to edit with the shared Markdown editor (the PC's and Android's `NoteDoc`): headings, bold, italic, underline, strikethrough, code, lists, checklists with boxes to tap, quotes, links, rules, and tables or HTML kept as they are. The toolbar above the keyboard has the text style, the marks, lists, Indent and Outdent on a list item, quote, link, undo and redo, and the top has ← back to the place it was opened from, "Saved", Show Markdown, and a ⋯ with Move to folder and Delete note. The title is its own box, in the Light title size, with the note's folder under it; a note with no title is saved with its first line.
- Notes save 0.8 seconds after typing stops, as on Android and the PC, and again when the note closes. A new note is only made once something is typed. If the note was deleted meanwhile, what's typed is kept as a new note.
- Move, delete and folder changes put up the Undo bar at the bottom, with the Android app's words ("Moved Lecture to School", "Deleted Camping trip", "Deleted the folder School. Its notes were kept.").
- Not on the iPhone yet: the Lists and Saved spots rows that Android's Notes page shows under the folders. Notes are rows in `waypoint.db`, not files, so nothing else is kept on disk.

### How the code is split

- `android/shared/` (`io.github.dl4p1n.waypoint.todo`) has To do's logic with no UI in it, on the shared database rows and kotlinx-datetime: `TodoRows` (order, day groups, detail line, marks, Hide done), `TodoStore` (add, Done, reopen, rename, delete and its undo, each one transaction, writing what the Android app's TodoRepository writes, History rows and reminders included), and `TodoModel` (the screen's state and actions, with the Undo bar). Its tests (`TodoRowsTest`, `TodoStoreTest`) run on the JVM and the iPhone simulator.
- Reading a typed line and the repeat rules are shared by both phones on kotlinx-datetime: `core.capture.QuickCapture` (with `CaptureWords`, its "Added ..." text and hints), `core.Recurrence`, and `core.plan` (`ReminderPlan`, `RepeatRules`). The Android app's `QuickCapture`, `Messages.added`, `ReminderPlan`, `ItemRules.finish` and `Recurrence.next` only map them to java.time, so Android reads and repeats exactly as before. Their tests (`QuickCaptureTest`, `QuickCaptureVectorsTest` over `tests/vectors/quick-capture.json`, `RecurrenceTest`) run on the JVM and the iPhone simulator; the Android app keeps its own `QuickCaptureTest` and vector run through the mapping.
- `android/shared/` (`io.github.dl4p1n.waypoint.lists`) has Lists' logic: `ListsStore` (every change on the Lists page, each one transaction, writing what the Android app's ListsRepository writes; Shopping goes through `TodoStore`, History included), `ListsModel` (the state both Lists screens share, with the Undo bar, as Android's ListsViewModel), and `ListsDemo` (made-up lists for a test launch). The rules and words were already shared (`core/Lists.kt`). Its tests (`ListsStoreTest`) run on the JVM and the iPhone simulator.
- `android/shared/` (`io.github.dl4p1n.waypoint.notes`) has Notes' logic: `NoteStore` (every change to notes and folders, each one transaction, writing what the Android app's NotesRepository writes; notes write no History there either), `NoteRows` (the list rows, counts, titles and the move pickers, as Android's NotesViewModel.rows), `NotesModel` (the pages' state, search, which page shows, and the Undo bar), `NoteEditorModel` (one open note and its autosave, as Android's NoteEditorViewModel) and `NotesDemo` (made-up notes for a test launch). The Markdown reader and editor model were already shared (`core/notes`). Its tests (`NoteStoreTest`, `NoteRowsTest`, `NoteEditorModelTest`) run on the JVM and the iPhone simulator.
- `android/composeApp/` draws the screens with Compose Multiplatform's Foundation only: `theme/` (the Android palette and sizes), `ui/Parts.kt` (done box, marks, headings, buttons), `todo/TodoScreen.kt`, `lists/ListsScreen.kt` (with `lists/DragOrder.kt`, the Android app's hold-and-drag order), `notes/` (the Notes pages, the line-per-field Markdown editor and its toolbar, ported from the Android app's ui/notes), `week/WeekScreen.kt` (with `WeekPicks`, the remembered filter), `home/HomeScreen.kt`, `nav/` (`Pages.kt` with every `Page` and the bar's `Tab`s, `BottomBar.kt`, `MoreSheet.kt`), `pages/ComingPages.kt` (one stand-in composable per page still to come: `BudgetPage`, `WaitingOnPage`, `BedtimePage`, `HistoryPage`, `FindPage`, `SettingsPage`), `ui/Icons.kt` (the navigation icons as vectors), `ui/Motion.kt` (the timings, row animation, push and Undo bar helpers), and `WaypointApp.kt` (the bar, the sheet and `PageContent`, which routes each page to its screen).
- The Android app is unchanged. It keeps its own To do (`TodoRepository`, `TodoViewModel`, `ItemGroups` on java.time, and its Jetpack Compose screens) and its own Lists (`ListsRepository`, `ListsViewModel`), whose Shopping goes through its TodoRepository so reminders and alarms stay in step, and its own Notes (`NotesRepository`, `NotesViewModel`, `NoteEditorViewModel`). It uses the shared capture reading and repeat rules through the java.time mapping above.

Why this way: the Android To do is built on its java.time `Item` and a view model that also runs reminders, alarms, doses, filters, suggestions and calendar rows, so moving it into shared code in one step would change a lot of Android code at once. Instead the shared module gets To do's rules on the database rows, which both phones store the same way, and the iPhone screen is written against them. Later screens follow the same pattern: logic in `shared`, drawn in `composeApp`, reusing `ui/Parts.kt`. To bring a page over, write its screen, route its line in `PageContent` (WaypointApp.kt) to it in place of its stand-in from `pages/ComingPages.kt`, and set it `live` in `nav/Pages.kt`; Budget also sets the bar's `budgetAlert`. The Android app can move onto the shared logic piece by piece, with its tests checking each step. The iPhone screens use Foundation rather than Material 3 because the Android look is mostly drawn by hand anyway, and Compose Multiplatform's Material 3 is now versioned separately from 1.12.x, so no new library was needed.

## How it is built

The app uses Kotlin Multiplatform with Compose Multiplatform. The Android app is written in Kotlin and Compose, so the plan is for both phones to share one copy of the logic and, where it fits, the screens.

- `android/shared/` is a Kotlin Multiplatform Gradle module with Waypoint's pure-Kotlin logic. No Compose and no Android classes, only the Kotlin standard library, kotlinx-serialization, kotlinx-datetime and Room. It targets Android, the iPhone (`iosArm64`) and the simulator on Apple-silicon Macs (`iosSimulatorArm64`), and the Android app depends on it. A plain JVM target is there only for the database tests. So far it holds:
  - the database: `WaypointDatabase` with every table's entity and DAO (To do items, reminders, History, lists, notes, sessions, calendars, the budget and sync's own tables), the sync triggers, and the schemas Room exports (`shared/schemas/`). Rows keep dates and times as the PC's text; `StoredForms` reads and writes them with kotlinx-datetime. Opening the file is the platform-specific piece (`expect fun waypointDatabaseBuilder`): Android opens `waypoint.db` in the app's databases folder with its own SQLite, and keeps its migrations and its java.time mappers (`ItemEntity.toItem()` and the like) in the app; the iPhone opens `Documents/waypoint.db` through SQLite bundled with the app (`androidx.sqlite:sqlite-bundled`).
  - the notes' Markdown reader and editor model, note listings, list rules, capture titles, quick capture's reading and the repeat and reminder rules
  - the calendar reader (ICS parser, repeat rules, event guesser, weekly series, correction words)
  - the sync model (hybrid clock, merge rules, schema reader, record JSON)
  - pairing's crypto, QR and typed code
  - the budget's heading and food purchase words

  Its tests are in `commonTest`. They read the same vector files the PC reads (`sync/`, `shared/calendar`) straight from the repo. They run on the JVM as part of the Android app's `testDebugUnitTest`, and on an iPhone simulator in CI, so both phones are checked against the same answers. Tests that compare the shared code with Java's own (`androidHostTest`) run on the JVM only. The database tests (`WaypointDatabaseTest`) open the database through the bundled SQLite on the simulator and on the plain JVM (`jvmTest`, also part of `testDebugUnitTest`); Room on Android needs a Context, so the Android app's instrumented tests cover it there. The other platform-specific piece is secure random bytes (`expect fun secureRandomBytes`).
- `android/composeApp/` holds the iPhone's Compose Multiplatform screens. For the iPhone it builds a static framework called `ComposeApp`. The screen is drawn by Compose code in `commonMain`, and `iosMain` wraps it in a `UIViewController`. The Android app keeps its own Jetpack Compose screens and doesn't use this module.
- `android/iosApp/` holds the Xcode side: a small SwiftUI shell (`iosApp/*.swift`) that shows the shared screen, `Info.plist`, and `project.yml`. [XcodeGen](https://github.com/yonaskolb/XcodeGen) makes `Waypoint.xcodeproj` from `project.yml`. The generated project is not kept in the repo. Before Xcode compiles anything, its build step runs `./gradlew :composeApp:embedAndSignAppleFrameworkForXcode`, which builds the Kotlin framework for whatever Xcode is building.
- `.github/workflows/ios.yml` runs on GitHub's free macOS runners. Apple's tools only run on a Mac, so you don't need one yourself. The workflow does this:
  1. Runs the shared tests on an iPhone simulator.
  2. Builds the Kotlin framework in Release for a real iPhone (arm64).
  3. Generates the Xcode project with XcodeGen.
  4. Builds `Waypoint.app` in Release with code signing turned off.
  5. Zips it into `Payload/Waypoint.app`. That zip is `Waypoint.ipa`.
  6. Uploads `Waypoint.ipa` as a workflow artifact.
  7. Builds the app for the simulator (Debug, arm64), installs it, and launches it with launch arguments, taking a screenshot each time: `-waypointDemo` (Home with a few made-up items, from an empty database), `-waypointPage Todo` (To do), `-waypointPage Todo -waypointAdd "<text>"` (To do after adding a line, on a later launch, so the items were kept), and `-waypointMore` (More's sheet open over Home). It then reads the app's `waypoint.db` with `sqlite3` to check the launches' items are in it. Two more launches show Lists: `-waypointListsDemo -waypointPage Lists` (a few made-up lists, from `ListsDemo`) and `-waypointPage Lists -waypointList Packing` (one list open), and the database is checked for them too. Three more show Notes: `-waypointNotesDemo -waypointPage Notes` (the folders, with made-up notes from `NotesDemo`), `-waypointPage Notes -waypointNotes All` (All notes) and `-waypointPage Notes -waypointNote "Camping trip"` (one note open), and the notes are checked in the database; then `-waypointPage Home` (Home with Shopping and the latest note) and `-waypointPage Notes -waypointMore` (the sheet over Notes, with its counts). Week gets one: `-waypointWeekDemo -waypointPage Week` (this week with a made-up college calendar, regular schedule and Personal filter from `WeekDemo`), and the calendar and schedule rows are checked in the database. One more launch adds a dated line (`-waypointPage Todo -waypointAdd "Dentist Friday at 3pm"`), screenshots it, and checks with `sqlite3` that it was kept as a Reminder due that Friday at 15:00 with its reminder. The screenshots, the app's log and any crash report are uploaded as **iphone-screenshots**. An ordinary launch has none of these arguments, and opens on Home. `-waypointPage` takes any page by name or label (`Home`, `Todo` or `"To do"`, `Week`, `Budget`, `WaitingOn`, `Bedtime`, `Lists`, `Notes`, `History`, `Find`, `Settings`); the old `-waypointPages` opens More's sheet, as `-waypointMore` does.

  The workflow runs on every push to `main` that changes `android/shared/`, `android/composeApp/`, `android/iosApp/`, the shared vector files (`sync/`, `shared/`, `tests/vectors/`), the Gradle build files or the workflow itself. You can also start it by hand from the Actions tab.

The `.ipa` is **unsigned**. No certificate, profile or Apple account is in the repo or in CI. SideStore signs the app on your own phone with your own free Apple ID.

App name: Waypoint. Bundle id: `io.github.dl4p1n.waypoint`. SideStore may add a suffix to the bundle id when it signs the app. That's normal.

## Getting the .ipa

1. On GitHub, open the repo's **Actions** tab and choose the **iOS** workflow.
2. Open the newest run that has a green tick. To start a new run, click **Run workflow**.
3. Under **Artifacts** at the bottom of the run page, download **Waypoint-ipa**. GitHub wraps it in a `.zip`. Unzip it to get `Waypoint.ipa`.
4. Copy `Waypoint.ipa` to the iPhone, for example with iCloud Drive, or by saving it to Files from a browser on the phone. You can also send the artifact's link to the phone and download it there.

GitHub deletes artifacts after 30 days. If yours is gone, run the workflow again.

## Installing SideStore from Windows (one-time setup)

SideStore is an app store that runs on the iPhone. It signs apps with your Apple ID and refreshes them on the phone, so after the first setup you don't need the PC.

1. **Install iTunes from Apple's website**, not the Microsoft Store version. It brings the Apple Mobile Device USB driver that Windows needs to talk to the iPhone. You don't need to open iTunes afterwards.
2. **Connect the iPhone by USB**, unlock it and tap **Trust** when it asks.
3. **Run iloader** on the PC. iloader is SideStore's installer for Windows and Linux; get it from the SideStore website or its GitHub releases. Sign in with an Apple ID. A spare free Apple ID works fine. iloader installs SideStore on the phone and puts a pairing file on it, which SideStore needs to install and refresh apps by itself.
4. **Turn on Developer Mode** on the iPhone: **Settings → Privacy & Security → Developer Mode**. The phone restarts. After it restarts, confirm that you want Developer Mode on. The switch only appears after a sideloaded app is on the phone.
5. **Trust the developer profile** if iOS asks: **Settings → General → VPN & Device Management**, then pick your Apple ID and tap Trust.
6. **Install LocalDevVPN** from the App Store and turn it on. SideStore uses it to talk to the phone's own install service without a computer. Keep it on whenever SideStore installs or refreshes apps.

## Installing Waypoint

1. Turn on LocalDevVPN.
2. Open SideStore and go to **My Apps**.
3. Tap **+** and pick `Waypoint.ipa` in Files.
4. SideStore signs it with your Apple ID and installs it. Waypoint appears on the home screen.

To update Waypoint, install the newer `Waypoint.ipa` the same way. It replaces the old one.

## Known limits

- **7-day signing.** Apps signed with a free Apple ID stop opening after 7 days. SideStore refreshes them before then. Open SideStore now and then with LocalDevVPN on and tap **Refresh All**, or let its background refresh do it. If an app does expire, refresh it in SideStore; your data stays.
- **3 apps per free Apple ID.** A free Apple ID can have at most 3 sideloaded apps active at once, and SideStore itself is one of them. That leaves room for Waypoint and one more. Apple also limits how many new app IDs you can register each week.
- **No push notifications or iCloud** from a free Apple ID. Those need a paid developer account, so the iPhone app can't rely on them.
- **Building needs GitHub Actions.** Apple's tools only run on macOS, so a Windows PC can't build the iPhone app locally. Gradle can type-check the iPhone code on Windows (`./gradlew :composeApp:compileIosMainKotlinMetadata :shared:compileIosMainKotlinMetadata`, against Apple's real APIs), but only the macOS runner links the real framework and app.
