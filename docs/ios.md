# The iPhone app

The iPhone app is at an early stage. For now it shows one screen, "Waypoint" and "iPhone build works", to prove the build works from start to finish. Waypoint's features will move over bit by bit.

## How it is built

The app uses Kotlin Multiplatform with Compose Multiplatform. The Android app is written in Kotlin and Compose, so the plan is for both phones to share one copy of the logic and, where it fits, the screens.

- `android/shared/` is a Kotlin Multiplatform Gradle module with Waypoint's pure-Kotlin logic. No Compose and no Android classes, only the Kotlin standard library, kotlinx-serialization, kotlinx-datetime and Room. It targets Android, the iPhone (`iosArm64`) and the simulator on Apple-silicon Macs (`iosSimulatorArm64`), and the Android app depends on it. A plain JVM target is there only for the database tests. So far it holds:
  - the database: `WaypointDatabase` with every table's entity and DAO (To do items, reminders, History, lists, notes, sessions, calendars, the budget and sync's own tables), the sync triggers, and the schemas Room exports (`shared/schemas/`). Rows keep dates and times as the PC's text; `StoredForms` reads and writes them with kotlinx-datetime. Opening the file is the platform-specific piece (`expect fun waypointDatabaseBuilder`): Android opens `waypoint.db` in the app's databases folder with its own SQLite, and keeps its migrations and its java.time mappers (`ItemEntity.toItem()` and the like) in the app; the iPhone opens `Documents/waypoint.db` through SQLite bundled with the app (`androidx.sqlite:sqlite-bundled`).
  - the notes' Markdown reader and editor model, note listings, list rules and capture titles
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
- **Building needs GitHub Actions.** Apple's tools only run on macOS, so a Windows PC can't build the iPhone app locally. Gradle can configure and type-check the shared module on Windows, but only the macOS runner links the real framework and app.
