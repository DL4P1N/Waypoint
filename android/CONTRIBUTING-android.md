# Working on the Android app

The phone app ports the PC app (src/Waypoint.App, src/Waypoint.Core). Match the PC's wording and behaviour, and its
look: solid dark, square corners, thin 1 dp rules, white words, colour only for meaning.

Build and test from `android/`:

```
./gradlew assembleDebug testDebugUnitTest      # build, and the JVM tests (app and shared)
./gradlew :shared:jvmTest                      # the shared module's tests on a plain JVM, with a bundled SQLite
./gradlew connectedDebugAndroidTest            # Room, migration and Compose tests on a device
```

## Modules and what lives where

| Module | What's in it |
|---|---|
| `shared/` | Kotlin Multiplatform (Android, iPhone, JVM), no Compose and no Android classes. The database (`data/`: entities, DAOs, `WaypointDatabase`, sync triggers), and the logic for To do, filters, Week and the calendar, Waiting on, History, Find, Lists, Notes, the evening and Bedtime, Home, Budget, notification plans and the sync engine (`sync/`) |
| `app/` | The Android app: Jetpack Compose screens (`ui/`), navigation, alarms and notifications, the widget, the Quick Settings tile and share target, backups, the database's Android side (opening the file, migrations, repositories, mappers to java.time models), and Android's sync pieces (keystore, NSD, pinned TLS, WorkManager) |
| `composeApp/` and `iosApp/` | The iPhone: Compose Multiplatform screens, and the SwiftUI shell Xcode builds. See `docs/development.md` and `docs/design/iphone.md` |

Put new logic in `shared/` when both phones need it, and keep it free of java.time and Android classes. Put it in
`app/` when it needs Android.

Tests follow the same split:

- `shared/src/commonTest` runs on the JVM (`:shared:jvmTest`), on Android's JVM host (it runs as part of
  `testDebugUnitTest`) and on an iPhone simulator in CI. `androidHostTest`, `jvmTest` and `iosTest` hold what only
  one of them can run. These tests read the same vector files the PC reads (`sync/`, `shared/`, `tests/vectors/`).
- `app/src/test` holds JVM tests for the Android app's own logic. `app/src/testShared` holds helpers they share.
- `app/src/androidTest` holds instrumented tests (Room, migrations, Compose) for a device or emulator. CI compiles
  them and doesn't run them, so run them on a device when you change what they cover.
- The iPhone's tests run on GitHub Actions (`.github/workflows/ios.yml`), since Apple's tools need a Mac.

## Pages and navigation

The app has a bottom bar with five buttons: Home, To do, Week, Budget and More. The page showing is white and
lifted 5 dp with a 2 dp line under it; a small red dot on Budget's banknote means a payment needs an answer. More
lifts a sheet above the bar (the page dims) with Find at its top, then Plan (Waiting on, Bedtime), Keep (Lists, Notes,
History) and Settings. Home is the start page: a glance at To do, money, tonight, shopping, waiting and the latest
note. To do is only tasks.

| Route | Page | Reached from | Package |
|---|---|---|---|
| `Route.Home` | Home (the start page) | bar | `ui/home` |
| `Route.Todo` | To do | bar; More's Waiting on opens it on the Waiting on filter | `ui/todo` |
| `Route.Week` | Week | bar | `ui/week` |
| `Route.Budget` | Budget (`BudgetPurchase(id)` opens a purchase from Find) | bar | `ui/budget` |
| `Route.Lists` | Lists | More | `ui/lists` |
| `Route.Notes` | Notes | More | `ui/notes` |
| `Route.History` | History | More | `ui/history` |
| `Route.Settings` | Settings | More | `ui/settings` |
| `Route.Bedtime` | Bedtime's settings on their own | More | `ui/settings` |
| `Route.Find` | Find anywhere | More's magnifier | `ui/find` |

Screens that open over any page: `Edit(itemId)` (0 adds a new item).

Outside the app: the Up next widget (`widget/`, Jetpack Glance) and the Quick Settings tile and share target
(`capture/`). The tile and a share put text in To do's capture box through `CaptureActivity.pending`, so it's read by
the same QuickCapture as typing.

- Routes are in `NavigationKeys.kt`. `Pages` in `Pages.kt` has one line per page; `Tab` is the bar and `MoreItem`
  the sheet. The bar and sheet are in `ui/nav`, Home's picks and words in `core/home/HomeSummary.kt` (unit tested).
- Home is always at the bottom of the stack. Back from any page comes Home; Back closes More first.
- A screen opened over a page (Edit, an open list, a note) has the whole screen: the bar slides away while it shows.
- Motion is short and calm, from `ui/common/Motion.kt` (150, 220 and 250 ms; decelerate in, accelerate out, no
  bounce): pages crossfade with a few dp of rise, a screen opened over a page slides in and Back reverses it (with
  the predictive back swipe), More's sheet rises as the page dims, and LazyColumn rows use `animateItem` with
  `Motion.rowFade`/`Motion.rowPlace`. The phone's "Remove animations" setting turns it all off.
- **Adding a page:** add a `Route`, make `ui/<page>/<Page>Screen.kt`, add one line to `Pages`, and a `Tab` or
  `MoreItem` so it can be reached.
- **Working on a page:** stay in your own package. Each page has:
  - `XxxScreen()`, the page itself. Start it with `PageScaffold(title = "...")`.
  - `xxxEntries()`, for screens of its own (a form, an editor). Put the key in your package
    (`@Serializable data class NoteEditor(val id: Long) : NavKey`), register it with `entry<NoteEditor> { ... }`
    in `xxxEntries()`, and open it with `LocalAppNav.current?.open(NoteEditor(id))`.
- `LocalAppNav.current` gives `open(key)`, `back()`, `goTo(route)` and `openMore()`. It's null in a test that
  shows one screen on its own, so use `?.`.
- Get the app's data with `WaypointApp.of(LocalContext.current)` and build your ViewModel with `viewModel { ... }`.

## Theme

Never write a colour in a screen. Read them from the theme. They're all in `ui/theme/WaypointColors.kt`, taken from
the PC's dark palette, so they can be changed in one place.

`WaypointTheme.colors.<token>`:

| Token | Use |
|---|---|
| `background` | The page |
| `surface` | Cards, the Undo bar, fields, menus, dialogs, the picked row |
| `surfaceHover` | A row or menu line while it's pressed |
| `rule` | 1 dp lines and quiet borders |
| `text` / `secondaryText` | Words / details, headings over groups, hints |
| `accent` / `onAccent` | The main button's fill, focus, picked bars / words on the accent (black) |
| `urgent` | Mark: due today. Never for mistakes, never for anything late |
| `soon` | Mark: an exam in the next 3 days |
| `school` | Mark: any other deadline or exam (the accent) |
| `money` | Mark: money and shopping |
| `quiet` | Mark: plain or overdue. Also disabled words |
| `finished` | A done row's title, detail and mark |
| `boxFrame` | An open check box's frame |
| `scrollThumb`, `scrollThumbActive`, `scrim` | Scroll bars, behind dialogs |

The accent follows Settings, Look (the PC's gray, blue, amber, teal and mono, in `ui/theme/Accents.kt`):
`MainActivity` passes it to `WaypointTheme(accent)`, and every token and Material slot changes with it. So read
`WaypointTheme.colors.accent` each time, never keep a copy of it.

Plain Material parts already follow the palette: `MaterialTheme.colorScheme.primary` is the accent,
`surfaceContainer` is the surface, `outlineVariant` is the rule, and `error` is secondary text (the PC shows
mistakes in grey, never red).

Type is Selawik, Microsoft's open match for Segoe UI, with no extra letter spacing:

| Style | Use |
|---|---|
| `headlineSmall` | Page title, 24 sp Light |
| `titleLarge` | 20 sp SemiBold headings in dialogs |
| `titleMedium` | Settings section title, 17 sp SemiBold |
| `titleSmall` | Group heading ("Today"), 15 sp Regular, in secondary text |
| `labelMedium` | Sub-heading ("Scheduled") or field label, 13 sp |
| `bodyLarge` / `bodyMedium` | Row title or field text 16 sp / detail line 14 sp |
| `labelLarge` | Buttons, chips, menu items, 14 sp Regular |

Every Material shape is square. Material's buttons and icon buttons are still round by default, so use the shared
components below instead. The only rounding is `PressShape` (4 dp), for the ⋯ press fill and a selected row.
Headings are sentence case, never capitals. Use SemiBold only for something picked.

Settings, Look, Text size multiplies every sp. A dialog, menu or picker is its own window and would miss it, so import
`Dialog`, `AlertDialog`, `DatePickerDialog` and `DropdownMenu` from `ui.common`, not from Compose (`WindowsTest` checks).

## Shared components (`ui/common`)

| Component | What it is |
|---|---|
| `PageScaffold(title, actions, snackbarHost, bottomBar) { padding -> }` | Every page's frame: top bar with the title, a rule under it, and the Undo bar host |
| `PageTopBar(title, actions)` | The top bar on its own |
| `EmptyPage(padding, text)` | "Nothing here yet." in the middle of a page |
| `PageTitle`, `SectionHeading`, `SubHeading`, `SettingsSectionTitle`, `Note` | Headings and quiet notes |
| `PageMargins.Start` / `.End` | 20 dp / 16 dp page margins |
| `PrimaryButton(text, onClick)` | The main action: accent fill, black words. One per screen or card, first |
| `SecondaryButton(text, onClick, quiet = false)` | Any other button: 1 dp white frame. `quiet` gives the rule frame of the PC's page actions |
| `LinkButton(text, onClick)` | Small button with no frame, in secondary text ("Skip", "Hide this") |
| `ButtonPair(confirm, onConfirm, onDismiss)` | Cancel, then the main action, at the end of a form or dialog |
| `MoreButton(onClick, description)` | The ⋯ button. Say "More for {title}" |
| `WaypointMenu`, `WaypointMenuItem`, `WaypointMenuDivider` | A row's menu: square, surface, rule frame, no shadow |
| `UndoBarHost(state)` / `UndoBar(...)` | The Undo bar: message, outlined Undo, and a ✕ |
| `DoneBox(done, pressed)` | The To do box: an empty square, a white X when done. It only draws: put it in a 48 dp toggle target |
| `TickBox(checked)` / `CheckRow(text, checked, onCheckedChange)` | The PC's form check box (accent fill, black tick) with its words. Use it instead of a Switch |
| `MarkBar(color)` | The 3 dp mark beside a row |
| `PickDateDialog` | Date picker |

## Settings

`ui/settings/SettingsScreen.kt` lists the sections in the PC's order: Look, Work, Classes, Bedtime, Feedback, and
About last. Each section is its own file (`LookSection.kt` and so on), so add your rows only in your section's
file. A new section is a new file plus one line in the `sections` list. Use `SettingsSectionTitle`, `CheckRow` and
`Note`, and save as soon as something changes, as the PC does.

## Database

Room. Everything stays on the phone. The database is shared with the iPhone app: its entities, DAOs and
`WaypointDatabase` are in `shared/src/commonMain/.../data/`, and keep dates and times as the PC's text forms
(`StoredForms` reads them with kotlinx-datetime). The Android app's side is in `app/.../data/`: opening the file
(`WaypointDatabaseAndroid.kt`), the migrations, the repositories, and the mappers to the app's java.time models
(`ItemEntity.toItem()`, `ItemEntity.of(item)` and the like). Shared code can't use java.time or Android classes, so a
new entity keeps to strings and numbers, and its mapper goes in the app. Every DAO function in shared code is
`suspend` or returns a `Flow`.

### Sync-ready rules (every table of the user's data)

The app syncs with the PC as an option, so every table is ready for it:

1. **uid.** Each row has `uid TEXT NOT NULL`, a random UUID made when the row is made and never changed, with a
   unique index. Leave it `""` in Kotlin: the database makes one on insert and keeps it on every update. If you need
   the uid before saving, set it yourself with `Sync.newUid()`. Changing a set uid to another fails.
2. **changed_at.** Each row has `changed_at TEXT NOT NULL`, the UTC moment it last changed
   (`2026-12-08T14:05:09.120Z`). Leave it `""` (or unchanged) and the database stamps it on every insert and update.
   An update that sets its own new value keeps it; that's for sync later.
3. **Deletes leave a tombstone.** Deleting a row writes `tombstones(table_name, uid, deleted_at)` by itself. We chose
   a tombstones table over a `deleted` flag so that no query has to filter deleted rows. Inserting a row again with
   the same uid (an Undo, say) takes its tombstone away.
4. **Links between rows** use the local Long id (`item_id`, `parent_item_id`), as Room expects. Sync will turn them
   into uids by joining on the linked table, so only ever point at a row of a synced table, and never keep ids
   inside text (JSON, lists in a column).
5. Use `@Insert`, `@Update`, `@Upsert` or `@Delete`. **Never `OnConflictStrategy.REPLACE`:** it deletes and
   remakes the row, which gives it a new uid.

The triggers that do all this are in `data/Sync.kt` (shared) and are put in place each time the database opens.
`SyncConventionTest` fails if a table misses a rule.

A table of short-lived state that's only about this phone (a reminder card showing now, `reminder_cards`, or an item
held for "after this", `after_this`) doesn't sync: list it in `Sync.LOCAL_ONLY` instead of `Sync.TABLES`, and it
needs no uid or changed_at.

### Adding a table

1. Write the entity in your own file in the shared module, with the two sync columns:

   ```kotlin
   @Entity(tableName = "list_entries", indices = [Index("list_id"), Index(value = ["uid"], unique = true)])
   data class ListEntryEntity(
     @PrimaryKey(autoGenerate = true) val id: Long = 0,
     @ColumnInfo(name = "list_id") val listId: Long,
     val text: String,
     @ColumnInfo(defaultValue = "''") override val uid: String = "",
     @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
   ) : Synced
   ```

2. Write its DAO in your own file.
3. In `WaypointDatabase.kt`: add the entity to `entities` (before `TombstoneEntity`, which stays last), add a DAO
   getter, and raise `VERSION` by 1.
4. Add the table name to `Sync.TABLES`.
5. Add a migration (below), and build once: Room writes `shared/schemas/.../<version>.json`. Commit that file.

### Adding a migration

- Write it in the shared `SharedMigrations.kt` (`android/shared`, `data/`) as its own object, `Migration(old, new)`,
  overriding `migrate(connection: SQLiteConnection)`, and add it to `SharedMigrations.ALL`. Both phones run those. The
  app's `Migrations.kt` holds only the ones up to version 16, from before the iPhone had the database: a new one added
  there would leave every iPhone unable to open its data.
- Copy each `CREATE TABLE` and `CREATE INDEX` from the new schema JSON (`createSql`, with `${TABLE_NAME}` filled in),
  and use `IF NOT EXISTS`, so the migration stands alone and can be renumbered when branches are merged.
- A new column on an old table: `ALTER TABLE ... ADD COLUMN`, with the same `defaultValue` as the entity's
  `@ColumnInfo`. A table that should sync needs `uid` and `changed_at` with a unique index on `uid`, as
  `Migrations.addSyncColumns` gave the older tables.
- `SharedMigrationsTest` (`:shared:jvmTest`, so CI runs it) builds a file of every version an iPhone can hold from
  `shared/schemas`, opens it the way the iPhone does, and checks its rows are still there. It fails if the version was
  raised with no shared migration. `PhoneBackupsTest` fails at the same time until the iPhone's restore can take a
  backup made before the update (`PhoneBackups.OLDEST`).
- Test it on Android with `MigrationTesting` (androidTest, `data/MigrationTesting.kt`):

  ```kotlin
  @get:Rule val migrations = MigrationTesting.helper()

  @Test fun version_3_keeps_lists() {
    val db = MigrationTesting.upgrade(migrations, from = 2) { old -> old.execSQL("INSERT INTO ...") }
    val rows = MigrationTesting.rows(db, "SELECT * FROM lists")
    ...
  }
  ```

  `MigrationTest.every_version_upgrades_to_the_latest` already checks every old version reaches the latest.

### Backups

Settings, Backup copies every table into one SQLite file, and Restore puts every table back (`DatabaseCopy.restoredTables`),
so a new table, synced or phone-only, is backed up and restored by itself. `BackupRoundTripTest` gives every table a
row and checks it comes back. The file's format is in `docs/backup-format.md`.

## Debug seeder

Debug builds have `debug/SeedReceiver.kt`. It wipes the database and fills it with made-up data:

```
adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.SeedReceiver --es mode demo    # a made-up week
adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.SeedReceiver --es mode seed    # the screenshot set
adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.SeedReceiver --es mode clear   # empty
```

Another app can't reach it or the other debug receivers: they ask for `android.permission.DUMP`, which adb's shell
holds. The app's own process, where the instrumented tests run, can always reach them.

To seed your page, add a private function for your tables and call it from `demo` (and `seed` if it helps
screenshots). Use only made-up names, places and amounts.

## Words

Plain, kind wording, as on the PC. No em dashes anywhere. "Done" is the one word for finished and "Delete" the one
for removing. Never count or colour what's late. No streaks, locks or tracking.

## Tests

- JVM tests (`src/test`) for all logic, with the clock and time zone passed in.
- Compose tests (`src/androidTest`) for each screen's main flows. Find controls by test tag or by what TalkBack says.
- Tests that change data use an in-memory database or `MigrationTesting`, never the phone's real data.
