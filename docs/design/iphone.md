# How the iPhone app is built

The user guide is [phones.md](../phones.md); building, CI, and the rules for iPhone code are in [development.md](../development.md#iphone). This page is how the app is put together.

## Modules

The phones use Kotlin Multiplatform. Both share one copy of the logic; Android draws its screens in Jetpack Compose, and the iPhone in Compose Multiplatform.

- **`android/shared/`** holds Waypoint's pure-Kotlin logic: no Compose and no Android classes, only the standard library, kotlinx-serialization, kotlinx-datetime, and Room. It targets Android, `iosArm64`, `iosSimulatorArm64`, and a plain JVM for the database tests. It has:
  - the database, `WaypointDatabase`, with every table's entity and DAO, the sync triggers, and Room's exported schemas (`shared/schemas/`). Rows keep dates and times as the PC's text; `StoredForms` reads and writes them with kotlinx-datetime. Opening the file is the platform piece (`expect fun waypointDatabaseBuilder`): Android opens `waypoint.db` with its own SQLite and keeps its migrations in the app; the iPhone opens `Documents/waypoint.db` through bundled SQLite (`androidx.sqlite:sqlite-bundled`);
  - each page's logic (below), quick capture, repeats and reminder plans, the calendar reader and guesser, notifications set ahead, the sync engine, pairing's crypto and codes, the backup format, and the look.
- **`android/composeApp/`** draws the iPhone's screens with Compose Multiplatform's Foundation (not Material 3, since the look is mostly drawn by hand) and builds a static framework, `ComposeApp`. `commonMain` has the screens; `iosMain` wraps them in a `UIViewController` and holds the iPhone-only pieces.
- **`android/iosApp/`** is the Xcode side: a small SwiftUI shell, `Info.plist`, the Up next widget, and `project.yml`, which XcodeGen turns into the project.

Tests in `shared/src/commonTest` read the same vector files the PC reads, and run on the JVM and on an iPhone simulator in CI. `androidHostTest` holds tests that compare with Java's own code, and the database tests (`WaypointDatabaseTest`) run through bundled SQLite on the simulator and the JVM.

## Pages and their code

Each page's logic is in `shared`, with a model holding its state and Undo bar, drawn by a screen in `composeApp`. The Android app runs on the same logic, mapped to java.time where it needs to.

| Page | Logic in `shared` | Screen in `composeApp` |
| --- | --- | --- |
| Home | `HomeGlance`, `WeekStore.observeCommitments` | `home/HomeScreen.kt` |
| To do | `todo`: `TodoRows`, `TodoStore`, `TodoModel`, `RowActions` (the row menu, picking several, Reschedule), `filters`: `TodoFilters`, `FilterStore`; `core.capture.QuickCapture`, `core.Recurrence`, `core.plan` | `todo/TodoScreen.kt` |
| Add and Edit | `todo`: `ItemForm` (the rules, which Android runs too), `EditModel` | `todo/EditScreen.kt`, over any page |
| Doses | `doses`: `Doses`, `DoseStore` (which Android runs too) | To do's and Home's rows, notifications |
| Week | `week`: `WeekModel`, `WeekStore`; `calendar.SeriesCorrections`, `TimeToLeave` | `week/WeekScreen.kt` |
| Budget | `budget`: `BudgetStore`, `BudgetModel`, `BudgetOps`, `BudgetPage` | `budget/` |
| Waiting on, History, Find | `WaitingStore`, `HistoryStore`, `FindStore` / `FindAnywhere` | `waiting/`, `history/`, `find/` |
| Lists | `lists`: `ListsStore`, `ListsModel` | `lists/ListsScreen.kt`, `lists/DragOrder.kt` |
| Notes | `notes`: `NoteStore`, `NoteRows`, `NotesModel`, `NoteEditorModel`; `core/notes` for Markdown | `notes/` |
| Bedtime | `evening`: `EveningStore`, `BedtimeChoices`, `BedtimeRoutine`, `StoredEveningCalendar` | `bedtime/` |
| Settings | `EveningStore` (work hours), `calendar.ScheduleRules` and `ScheduleStore` (the regular schedule), sync and backup | `settings/` |

`nav/Pages.kt` lists every page and the bar's tabs; `WaypointApp.kt` routes each page to its screen. `ui/Parts.kt` has the shared parts (done box, marks, headings, buttons), `ui/Motion.kt` the timings, and `theme/` the palette from `shared/look/themes.json`. Selawik is bundled under `composeResources/font` with its OFL licence.

Week needs the course code rule from `shared/calendar/runtime/rules.json`, and sync needs `sync/schema.json`. Gradle tasks (`:composeApp:generateCalendarRules`, `:composeApp:generateSyncSchema`) write each file word for word into a generated Kotlin constant at build time, split under the JVM's 64 KB string limit, so there's no copy to keep in step.

## Running on the phone

`iosMain` has:

- `WaypointPhone.kt`: the app while it runs, screen or not: the database, the models, setting notifications, and the app's one `BGAppRefreshTask`, which other background work joins with `addRefreshJob`.
- `MainViewController.kt`: `startWaypoint()`, which the Swift app's init calls so notification buttons work before any screen shows.
- `IosNotifications.kt`: `UNUserNotificationCenter` as the shared `PhoneNotificationCenter`.
- `sync/IosSync.kt` and `sync/QrScannerView.kt`: sync wired to the iPhone's network, Bonjour and Keychain, and the pairing camera (AVFoundation's QR reader, since VisionKit's scanner is Swift-only).
- `DocumentStatementPicker.kt` and `DocumentBackupFiles.kt`: the document picker for bank files and backups.
- `AppLog.kt`, `CrashLog.kt` (uncaught Kotlin stack traces in `Documents/crash.txt`, trimmed to 64 KB), and `StartupSteps.kt` (how far a launch got).

## Notifications

iOS keeps at most 64 waiting notifications per app, so the app sets them ahead rather than waking to check. `shared`'s `notify` package builds three lists (To do's reminders, calendar reminders, and the evening's bedtime stages and summaries), merges them soonest first, and holds them to 64 (`NotificationSchedule`); when that cuts later ones off, the last slot is "Open Waypoint to keep reminders coming." While a dose is set ahead that note is always in the list, 24 hours before the last reminder of the dose that runs out first (`DoseNotifications.openNoteAt`), counted among the ones kept; it takes one place, and every refill moves it on, and takes down one that was shown. Each has a lasting id, so setting the list again replaces it. Time to leave adds two per commitment (`LeavePhoneReminders`, ids `leave:<ref>@<start>/<stage>`). Calendar reminders and Time to leave are set for their exact moment (a UTC trigger, `PhoneNotification.exact`), so a change of time zone or the hour the clocks go back doesn't move them; To do's and the evening's float, so 9:00 stays 9:00 wherever the phone is.

Doses (`DoseNotifications`, ids `dose:<item>@<day>/<time>`) have Took it, Not now and Skip. On Android an alarm at midnight moves an untaken dose on to its next day. Nothing wakes the iPhone app then, so each dose's next seven days are set ahead too (and its next day, however far off, when it comes less often), a day another device's midnight ended that this phone is still inside keeps its card (`DoseStore.stillToAsk`), and `DoseStore.catchUp` moves doses on, one day at a time, before anything reads or answers one: in each refill, and before Took it on To do or Home. An answer is always for the day its card was for, even if the app slept through the days since.

The list is set again when the app opens or comes back, after any change to the tables it's made from, after a notification's button, and in background refresh. `NotificationRefill` also marks bedtime stages and summaries that went out as sent, so they aren't sent twice, and takes a reminder's cards (every return of one that keeps reminding) out of the phone's list once its item is done or deleted, here or on another device. Buttons (`PhoneActions`, `PhoneReminders`) run in the background with Android's words.

## Sync

- **When**: when the app opens, when it comes back, 5 seconds after a change (`SyncOnChange` batches a burst, and ignores what a sync merged in), and as a job on the background refresh, asked for 15 minutes ahead while paired. An unpaired phone makes no socket and never looks on the network.
- **Local Network**: the first look for the PC brings up iOS's question (`NSLocalNetworkUsageDescription`, with `_waypoint-sync._tcp` in `NSBonjourServices`). Pair with your PC asks it up front with a short Bonjour look (`IosSync.askForLocalNetwork`). A connection made while the question is up waits for the answer (`ConnectWait`). If it's off, sync says so (`SyncWords.LOCAL_NETWORK_OFF`).
- **Finding the PC**: Bonjour, reached over IPv4; a routable IPv6 address only when IPv4 doesn't answer.
- **Where things are kept**: the identity file and private rows (the PC's bank profiles) are `Library/Application Support/Sync/sync-identity.json` and `sync-private.json`, kept out of iCloud and computer backups; the device key is in the Keychain, this device only. Neither is read before the first unlock after a restart (`IosSync.ready`). Keys and codes are never logged.
- **Bank profiles** arrive in `IosSync.privateRows`; `composeApp/budget/BankProfilesSource.kt` reads them and uses none (`BankProfiles.NONE`) until the PC has sent them.

The protocol itself is in [sync-design.md](sync-design.md).

## Calendar events

The iPhone reads the calendar links pasted into its own Settings (below). The events of every other calendar are the PC's, which come through sync, which keeps each record whole in `sync_held` since Android has no table for them. The shared `SyncedEvents` puts them in `calendar_occurrences`, the table Week, To do, the reminders, Time to leave and the summaries read, after each sync and when a correction changes. Done on one is written back into the kept record as a change made on this phone, so it reaches the PC. `EventMatches` then pairs typed items with events that are the same, as on Android, so each shows once. A phone that never paired is left alone, and so is every calendar the phone reads itself.

`TodoCalendar` picks the events To do shows; Home and the widget take theirs from it too. Find reads the stored occurrences itself (`findEvents`) and puts the ones To do shows under To do and the rest that are still to come under Week (general-calendar-plan.md 2.6).

## Calendar links

`shared`'s `calendar/links` is the Android app's link code on kotlinx-datetime, rule for rule: `CalendarLinks` (cleaning a pasted link, the words), `CalendarFetcher` (https only, at most 5 redirects, 30 seconds, 10 MB, ETag and body hash, the back-off), `CalendarTyping`, `CalendarFollow`, and `CalendarLinkReader`, which adds, reads, deletes and saves options. Android still runs its own copies in `app`; moving it onto these is left to do.

- **The only addresses opened** are the ones the user pasted and the ones those redirect to. `UrlSessionHttp` (iosMain) is one NSURLSession GET with no cookies, no cache and redirects refused, so `CalendarFetcher` follows them itself and never to plain http. Nothing is fetched while **Read calendar links** is off.
- **The links** are in `Library/Application Support/Calendars/calendar-links.json` (`FileLinkStore`), kept out of iCloud and computer backups, never in the database, a log or a message. A calendar deleted for good has its link forgotten at the next start.
- **When**: when one is added, when the app opens or comes back, on **Refresh now**, and as a job on the background refresh; a link is due an hour after its last good read.
- **With sync**: the calendar row syncs without its link, as on Android. `SyncedEvents` leaves the occurrences of a calendar this phone reads alone, and `CalendarLinkReader.afterSync` types them again when its options or corrections arrive.
- A typed item that stands in for an event follows it to a new day, and To do's bar says so with Undo.

## Start sessions

The rules are the shared `sessions/SessionRules.kt` (`SessionMachine`, `Activation`) and `SessionStore` (Android's `SessionRepository` without the suggestion), over the `activation_sessions` table that already syncs. `SessionModel` follows the table, so a session from the PC shows after a sync, and waits out a two-minute trial while the app is open. The check-in is also a notification set ahead (`SessionNotifications`, id `session:check-in`, planned by `NotificationRefill` from `SessionStore.goingNow`): Pause, End and finishing clear the session's check-in time, the `activation_sessions` change sets the list again, and the one waiting is taken away because it's no longer planned. One that went out leaves the phone's list once no session is going. It's merged with the reminders, so the 64 and the note still hold; it has no buttons, and a tap opens To do. `SessionCard` is on Home and To do; **Start now** and **Start with a tiny step** are in To do's row ⋯. Did it on one of the task's own steps goes through `TodoStore.finish`, so the step's reminders stop. The Android app runs the same `SessionMachine`: its `core/session/Activation.kt` keeps its java.time `Session` and hands each step to the shared one, with its own check of what **Open the work** may open. Its `SessionRepository` and stored rows are its own still, read as before.

The suggestion over To do is the shared `suggest` package: `NextAction`, `EnergyPicks`, `NotNowDeclines`, `SuggestionHabits` and `SuggestionCard` are the rules, which the Android app's `core/suggest` classes now only pass its own items to, and `shared/suggest/vectors.json` holds the cases the PC's `NextAction` and these both answer. `SuggestionStore` keeps what was passed on (in `KeyValues`, under the PC's preference names) and reads what's been learned from the synced tables; `SuggestionModel` is what `SuggestionArea` in `composeApp` shows. Pause on a session tells the store through `SessionStore`'s `onPause`.

## The Up next widget

The app works out the rows with the shared `WidgetSnapshot` (at most five, titles and times only, never notes) whenever the items, the calendars' events or the look change and after every refill. `WidgetBridge.kt` writes them as `up-next.json` in the app group's shared folder and calls into Swift to ask WidgetKit to redraw (`WidgetCenter.reloadAllTimelines`; WidgetKit has no Kotlin API). The widget (`android/iosApp/WaypointWidget/`, SwiftUI) reads the file, looks again every hour and just after midnight, and moves a row on when the day changes (to Tomorrow, Today or Overdue) with the bar and VoiceOver words the app wrote for that day in the row (`tomorrow`, `dueDay`, `pastDue`), so it never guesses a mark To do wouldn't show. A calendar event that covers several days (`lastDay`) stays today's until the last one, and one that isn't a deadline (`leaves`) is gone after it.

- **App group**: both targets ask for `group.io.github.dl4p1n.waypoint`. SideStore signs with `group.io.github.dl4p1n.waypoint.<TEAMID>`, so the app and widget read the group really granted from the profile in each bundle (`Shared/AppGroup.swift`), then try `group.<bundle id>` and the plain group. CI signs the `.ipa` ad hoc with the two `.entitlements` files so SideStore can read them.
- **No group** (extensions removed, or a signer that drops it): the app writes nothing, and the widget shows "Open Waypoint" with a line saying this install can't share Up next.
- **Check boxes** (iOS 17 and later, home screen sizes): a row carries its To do `id`, and its box is a `Button(intent:)` whose `ToggleDoneIntent` runs in the widget and makes or removes an empty file named by the id in the group's `widget-done` folder (`DoneChecks.swift`, the shared `WidgetChecks`). The widget never opens the database. It draws a row with a file as checked. The app takes the files in when it becomes active and on the background refresh (`takeWidgetChecks`): each open row named goes through `TodoModel.toggleDone`, as its box on To do would, and the files are deleted. Until then the item is still open in the database, so its reminders still come.
- **Render test**: the simulator grants any group, so `WaypointWidgetTests` draws the widget from made-up rows (small, medium, and lock screen, on Black and Sepia, and the no-group message) into `iphone-screenshots/widget`.

## The share extension

`android/iosApp/WaypointShare/` is a share-sheet extension (`com.apple.share-services`, text and one web link) with its own bundle id, `io.github.dl4p1n.waypoint.WaypointShare`, and the same app group as the widget. It has no access to the database: `ShareViewController` writes the shared words as a file in the group's `shared-in` folder and says so in an alert. The app takes the files in when it becomes active and on the background refresh (`takeWidgetChecks`, with the shared `SharedIn`): each becomes a plain task, on one line, at most 500 characters, and the file is deleted. With no app group the alert says this install can't share with Waypoint. CI signs the extension ad hoc with its entitlements, like the widget, and checks it is in the `.ipa`.

## CI launches

The iOS workflow launches the simulator build with arguments that seed made-up data and open a page, takes a screenshot each time, and checks the database with `sqlite3`. Every argument is described in `composeApp/.../Launch.kt`. The main ones:

- `-waypointPage <name>` opens a page (`Home`, `Todo`, `Week`, `Budget`, `WaitingOn`, `Bedtime`, `Lists`, `Notes`, `History`, `Find`, `Settings`); `-waypointMore` opens More's sheet.
- `-waypointDemo`, `-waypointListsDemo`, `-waypointNotesDemo`, `-waypointMoreDemo`, `-waypointWeekDemo`, `-waypointBudgetDemo`, `-waypointBedtimeDemo`, `-waypointWorkDemo`, and `-waypointLeaveDemo` put in made-up data for each page.
- `-waypointDoseDemo` adds a made-up daily dose, and `-waypointEdit <title>` opens the Edit form for the To do item with that title.
- `-waypointAdd "<text>"`, `-waypointList <name>`, `-waypointNote <title>`, `-waypointNotes All`, `-waypointFind <words>`, and `-waypointPair` act on the page.
- `-waypointBackground <name>` shows a background for that run without saving it.
- `-waypointStart <title>` does Start now on the open item with that title.
- `-waypointCalendarLink <address>` adds a calendar link as if pasted in Settings; the address is never written to the log.
- `-waypointNoSync` turns sync off for the run; `-waypointNotificationsReport` writes what was planned and set to `notifications.txt`.
- `-waypointStartupFile` writes each startup step to `startup.txt`.

Each launch touches a `launch-marker` file first, and `.github/scripts/ios-app-crash.sh` runs after it. It keeps `crash.txt`, `startup.txt`, the app's stderr, any crash report newer than the marker, the end of the app's log, and what the system said about the app ending, then clears them for the next launch. The script never fails; the step decides what fails.
