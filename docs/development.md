# Development

- [Project layout](#project-layout)
- [PC](#pc)
- [Android](#android)
- [iPhone](#iphone)
- [Tests shared by every app](#tests-shared-by-every-app)
- [CI](#ci)
- [Live sync interop test](#live-sync-interop-test)
- [Screenshots](#screenshots)
- [Made-up data only](#made-up-data-only)
- [Design docs](#design-docs)

## Project layout

| Path | What's there |
| --- | --- |
| `src/Waypoint.Core` | Database, capture, AI providers, calendar, budget, sync, and Discord logic, with no UI |
| `src/Waypoint.App` | The WPF tray app and its windows |
| `src/Waypoint.Mcp` | `waypoint-mcp.exe`, which relays MCP tool calls from AI apps to the running Waypoint over a pipe only this Windows user can open |
| `tests/Waypoint.Core.Tests` | Core tests |
| `tests/Waypoint.App.Tests` | In-process WPF tests, with no real input |
| `tests/SyncInteropHost` | The PC's real sync listener over a temp database, for the [live interop test](#live-sync-interop-test) |
| `android/shared` | Kotlin Multiplatform logic both phones use: the database, To do, lists, notes, Week and calendars, bedtime, Budget, sync, backups, and the look |
| `android/app` | The Android app: Jetpack Compose screens, alarms and notifications, the widget, the tile and share target, and Android's sync pieces |
| `android/composeApp`, `android/iosApp` | The iPhone app: Compose Multiplatform screens, and the SwiftUI shell Xcode builds |
| `sync/` | The sync contract (`schema.json`) and the vectors both sides test against |
| `shared/` | Files every app reads: calendar guessing rules, budget and import vectors, the suggestion's cases (`suggest/vectors.json`), and `look/themes.json` |
| `tests/vectors` | Quick capture and dose question vectors |
| `assets/icon`, `tools/IconGen` | `waypoint.svg`, the one source for the PC and Android icons, and the tool that draws them ([assets/icon/README.md](../assets/icon/README.md)) |
| `scripts/` | The live sync interop test and the screenshot scripts |
| `install.ps1` | The PC installer ([pc.md](pc.md#installing-and-updating)) |
| `uninstall.ps1` | Removes what the installer put there ([pc.md](pc.md#uninstalling)) |

## PC

Needs the .NET 10 SDK.

```powershell
dotnet run --project src/Waypoint.App      # run without installing
dotnet test                                 # every PC test
```

Run a copy beside your installed one with `WAYPOINT_DATA_DIR` and `WAYPOINT_TRIAL=1` ([settings.md](settings.md#environment-variables)).

### The database's version

`WaypointDatabase.Version` is kept in the file as `PRAGMA user_version`, as the phones keep Room's version. A database from before it has 0 and opens as it always did.

- A change an older version can still open (a table, a column or an index added, which the constructor makes on every open) adds 1. The older version opens that database and leaves the number alone, so `install.ps1 -Rollback` and the installer putting the previous version back keep working. A backup from such a newer version restores, and keeps its number.
- A change an older version must not open (a column that means something else from now on, a table rebuilt) moves `Version` to the next thousand. A version refuses a database from a later thousand before it changes anything (`DatabaseTooNewException`, which the window at start puts in plain words and offers the newest backup it can open), and refuses to restore such a backup before anything is replaced. Save a copy first, as the calendars change did, since going back then needs one.
- Only versions from this one on know to refuse, so the first such change has to wait until the version to go back to has the check.

### Environment variables for tests

| Variable | Does |
| --- | --- |
| `WAYPOINT_SCREENSHOTS` | A folder: `ScreenshotTests` draws the main window's pages there from made-up data. Skipped otherwise. |
| `WAYPOINT_PAGE_TIMES` | A file: `PageTimesTests` writes how long each page takes to open and refresh there, on made-up data of everyday and very large sizes. For reading by hand: no test passes or fails on a time. Skipped otherwise. |
| `WAYPOINT_WHISPER_TEST_DIR` | A folder with Whisper in it, for the transcription test. Skipped otherwise. |
| `WAYPOINT_SYNC_VECTORS` | Runs the sync vector sets still marked pending |
| `WAYPOINT_SYNC_ALWAYS_ON=1` | Every database turns sync on as it opens, for running the whole suite with sync on |
| `WAYPOINT_TEST_REGION` | The regional format the Core tests run in, such as `de-DE`. They run in US English otherwise, whatever the PC is set to. |
| `WAYPOINT_TEST_ZONE` | The time zone the Core tests run as, by its Windows id, such as `Tokyo Standard Time` or `Line Islands Standard Time`. They run in the PC's own zone otherwise, as they do for someone installing. CI runs in UTC, so run them east and west of it after changing a test's clock. |
| `WAYPOINT_SYNC_ADDRESSES` | A comma list of addresses for the pairing QR to give instead of this PC's own. Only for pairing from an emulator, which reaches the PC at 10.0.2.2. |
| `WAYPOINT_BUDGET_VECTORS_OUT`, `WAYPOINT_IMPORT_VECTORS_OUT`, `WAYPOINT_PAYMENT_VECTORS_OUT` | Write what the budget, import, and payment app vector tests worked out to that file |

## Android

Needs Android Studio, for its SDK and its JDK (the system Java may be too new), and `android/local.properties` or `ANDROID_HOME` to say where the SDK is: [installing on Android](phones.md#installing-on-android) has the steps. Build from `android/`. These lines are for Git Bash; in PowerShell set `$env:JAVA_HOME` first and run `.\gradlew`:

```bash
cd android
JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew assembleDebug testDebugUnitTest
JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew :shared:jvmTest
JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew connectedDebugAndroidTest   # with a device or emulator
```

[android/CONTRIBUTING-android.md](../android/CONTRIBUTING-android.md) says what lives where, how the pages are routed, and which tests run where. Put logic in `android/shared` when both phones need it, keeping it free of java.time and Android classes. A new page follows the same pattern: logic in `shared`, drawn in Jetpack Compose in `app` and in Compose Multiplatform in `composeApp`.

The debug build has a demo seeder for made-up data, which the instrumented screenshot test uses. It and the other debug receivers can only be reached by adb and the app itself.

### A signed release build

Give people a signed release build, not the debug one. The debug build has test parts that can replace the app's data, lets anyone with the phone unlocked and USB debugging on read that data, and is signed with a throwaway key that differs on every computer, so a copy built elsewhere can't update it.

1. Make a key once, outside the repo. `keytool` comes with Android Studio's JDK, in `jbr/bin`, and asks for the passwords:

   ```bash
   keytool -genkeypair -keystore ~/waypoint-release.jks -alias waypoint -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Put these in your own `~/.gradle/gradle.properties` (`C:\Users\you\.gradle\gradle.properties`), never in the repo's:

   ```properties
   waypoint.release.storeFile=C:/Users/you/waypoint-release.jks
   waypoint.release.storePassword=...
   waypoint.release.keyAlias=waypoint
   waypoint.release.keyPassword=...
   ```

3. Run `./gradlew assembleRelease` from `android/`. The app to share is `app/build/outputs/apk/release/app-release.apk`.

Without all four properties the release build comes out unsigned, as `app-release-unsigned.apk`, which phones won't install. Debug builds never need them.

**Back up the key and its passwords.** Android only updates an app from the same key, so if it's lost, everyone has to uninstall and start over. For the same reason, moving from the debug build to this one means uninstalling it, which deletes its data: use **Settings, Backup, Back up now** first, save the file outside the app, and restore it after. Raise `versionCode` in `android/app/build.gradle.kts` for each build you share.

## iPhone

Apple's tools only run on a Mac, so `.github/workflows/ios.yml` builds the iPhone app on GitHub's macOS runners. On Windows, Gradle can type-check the iPhone code against Apple's real APIs (from `android/`, with `JAVA_HOME` set as above):

```bash
./gradlew :composeApp:compileIosMainKotlinMetadata :shared:compileIosMainKotlinMetadata
```

`android/iosApp/project.yml` is turned into an Xcode project by [XcodeGen](https://github.com/yonaskolb/XcodeGen); the generated project isn't kept in the repo. Xcode's pre-build step runs `./gradlew :composeApp:embedAndSignAppleFrameworkForXcode`, which builds the Kotlin framework. App name: Waypoint. Bundle id: `io.github.dl4p1n.waypoint`.

Rules for iPhone code:

- **Never pass a Kotlin string to `NSLog`.** Kotlin/Native hands it over as a C string, so a `%@` in it reads bytes as an object pointer and crashes the app. Use `appLog(text)` (`AppLog.kt`), which doubles every `%`.
- Use `StartupSteps.step("...")` for a step worth knowing about if a launch stops.
- Run the app's own coroutines with `CrashLog.handler`, so one failed read or sync is written down and doesn't end the app.
- Read UIKit (`UIDevice` and the like) on the main thread only.

How the iPhone app is put together, its launch arguments, and its crash diagnostics are in [design/iphone.md](design/iphone.md).

## Tests shared by every app

The PC, Android, and the iPhone read the same vector files (`sync/`, `shared/`, `tests/vectors/`) straight from the repo, so all three are checked against the same answers. `android/shared`'s `commonTest` runs on the JVM (as part of `testDebugUnitTest` and `:shared:jvmTest`) and on an iPhone simulator in CI.

## CI

`.github/workflows/ci.yml` runs on every push to `main` and every pull request, except changes only to docs, Markdown, or assets. Nothing in it needs a secret, an emulator, or real data.

| Job | Runs |
| --- | --- |
| PC Core tests, PC App tests (Windows) | `dotnet test` for each, side by side, with animations off |
| Phone tests (JVM) | `:shared:jvmTest :app:testDebugUnitTest`, and `:app:compileDebugAndroidTestKotlin`, which compiles the device tests without running them |
| Live sync interop | The [interop test](#live-sync-interop-test) |

`.github/workflows/ios.yml` runs on pushes to `main` that touch `android/shared`, `android/composeApp`, `android/iosApp`, the shared vectors, the Gradle files, or the workflow, and can be started by hand. It:

1. runs the shared tests on an iPhone simulator;
2. builds the Kotlin framework and `Waypoint.app` in Release with code signing off;
3. checks the Up next widget is inside, signs both ad hoc with their app group entitlement (no certificate), and uploads `Waypoint.ipa` as **Waypoint-ipa**;
4. installs a Debug build on the simulator and launches it page by page on made-up demo data, checking the database with `sqlite3` after each, and uploads the screenshots and diagnostics as **iphone-screenshots**.

No certificate, profile, or Apple account is in the repo or in CI. SideStore signs the app on the phone ([phones.md](phones.md#installing-on-iphone)).

## Live sync interop test

`scripts/sync-interop.ps1` runs the PC's real sync listener (`tests/SyncInteropHost`, over a temp database of made-up rows) against the phone's real sync engine (`LiveInteropTest` in `android/shared`, on the JVM) over real TLS on 127.0.0.1. It pairs by QR and by typed code, syncs both ways, and checks that device-only values stay put. It never touches the real database or the installed app.

```powershell
powershell -File scripts/sync-interop.ps1
```

It needs the .NET 10 SDK, a JDK 17+, and `android/local.properties` (or `ANDROID_HOME`). CI runs the same test.

## Screenshots

**Every change to the UI refreshes the affected screenshots in `docs/images` in the same change.** If a change alters how a page looks on the PC, Android, or the iPhone, retake that page's pictures and commit them with the code, so the README always shows the app as it is. Screenshots use made-up data only.

| App | How to retake |
| --- | --- |
| PC | `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/screenshots-pc.ps1`. It runs only `ScreenshotTests` over a fresh temp database of made-up data, never your real data, and copies `pc-home`, `pc-todo`, `pc-week`, `pc-budget`, `pc-home-light` and `pc-home-sepia` (800x600) into `docs/images`. It fails if any is missing. |
| Android | `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/screenshots-android.ps1`, with one emulator running. It installs the debug app, runs the screenshot test on the demo data, and pulls the PNGs into `docs/images`. It replaces the app's data on that device, so use an emulator. |
| iPhone | Push, let the **iOS** workflow finish, then `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/screenshots-iphone.ps1` (or `-RunId <id>` for a particular run). It downloads **iphone-screenshots** from the newest successful run on main and copies `iphone-home`, `iphone-todo`, `iphone-week`, `iphone-budget`, `iphone-home-light` and `iphone-home-sepia` (400 px wide) into `docs/images`. Needs `gh`. |

Look at each picture before keeping it, and keep the file names the README uses.

## Made-up data only

The repo is public. Test data, screenshots, docs, and examples use made-up names only: banks and apps such as Northwind Bank, Contoso Card, Lucerne Card, Fabrikam, and Tailspin Pay, and no real people, addresses, or accounts. Real bank wording belongs only in your own `bank-profiles.json`, which is gitignored.

## Design docs

Design notes and plans, kept for reference. Some describe plans that were later changed; the code is the final word.

- [design/sync-design.md](design/sync-design.md): sync between the PC and the phones
- [design/look.md](design/look.md): the colours, marks, and motion
- [design/iphone.md](design/iphone.md): how the iPhone app is built
- [design/general-calendar-plan.md](design/general-calendar-plan.md): calendar links and local event types
- [design/ai-plan.md](design/ai-plan.md) and [design/ai-provider-layer.md](design/ai-provider-layer.md): optional AI, providers, and the MCP server
- [android/docs/backup-format.md](../android/docs/backup-format.md): the phones' backup file
- [shared/calendar/README.md](../shared/calendar/README.md): the calendar guessing rules
