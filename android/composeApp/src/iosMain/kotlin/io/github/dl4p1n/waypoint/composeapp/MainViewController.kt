package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import io.github.dl4p1n.waypoint.composeapp.find.FindModel
import io.github.dl4p1n.waypoint.composeapp.history.HistoryModel
import io.github.dl4p1n.waypoint.composeapp.settings.SettingsDeps
import io.github.dl4p1n.waypoint.composeapp.settings.SyncAccess
import io.github.dl4p1n.waypoint.composeapp.sync.IosSync
import io.github.dl4p1n.waypoint.composeapp.sync.QrScannerView
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.week.CalendarRulesFile
import io.github.dl4p1n.waypoint.composeapp.week.WeekPicks
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.find.FindStore
import io.github.dl4p1n.waypoint.history.HistoryStore
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import io.github.dl4p1n.waypoint.week.WeekModel
import io.github.dl4p1n.waypoint.week.WeekStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIViewController

/**
 * The iPhone app's root screen. Swift calls this as `MainViewControllerKt.MainViewController()`. It opens the shared
 * database in the app's Documents folder (waypoint.db, kept across launches), and keeps it and the pages' models (To
 * do, Week, Lists, Notes, Waiting on, History, Find) for as long as the app runs. Week reads the calendar rules shared with the PC
 * (CalendarRulesFile, written from shared/calendar/runtime/rules.json at build time) and remembers its filter in
 * NSUserDefaults. Settings gets PC sync (IosApp.sync, which also syncs on launch, on coming back to the front and
 * after changes, once paired), the shared EveningStore for work hours and the summaries, and the camera for pairing.
 */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController {
  val launch = LaunchOptions.read(NSProcessInfo.processInfo.arguments.map { it.toString() })
  val place = DatabasePlace()
  if (launch.demo) deleteDatabase(place)

  val db = IosApp.database(place)
  val scope = MainScope()
  val store = TodoStore(db, ::localNow)
  val todo = TodoModel(store, scope) { localNow().date }
  if (launch.demo || launch.add != null) scope.launch { launch.applyTo(store, todo) }
  val listsStore = ListsStore(db, ::localNow)
  val lists = ListsModel(listsStore, scope)
  if (launch.listsDemo) scope.launch { launch.applyTo(listsStore) }
  val prefs = KeyValues()
  val weekStore = WeekStore(db, GuessRules.fromJson(CalendarRulesFile.RULES_JSON), ::localNow, TimeZone::currentSystemDefault)
  // Week reads the database as it changes, so the made-up week shows as soon as it's in.
  if (launch.weekDemo) scope.launch { launch.applyTo(db) }
  val week = WeekModel(weekStore, scope, pickedFilterId = WeekPicks.filterId(prefs))
  val noteStore = NoteStore(db, ::localNow)
  val notes = NotesModel(noteStore, scope)
  if (launch.notesDemo || launch.notesPlace != null || launch.note != null) scope.launch { launch.applyTo(noteStore, notes) }
  val waitingStore = WaitingStore(db, ::localNow)
  val waiting = WaitingModel(waitingStore, scope) { localNow().date }
  val history = HistoryModel(HistoryStore(db, store), scope)
  // The iPhone has no Budget yet, so Find doesn't search purchases.
  val find = FindModel(FindStore(db, listsStore), scope)
  // Find types its words once the made-up items are in, so it finds them.
  if (launch.moreDemo || launch.find != null) {
    scope.launch {
      launch.applyTo(db, store, waitingStore)
      launch.applyTo(find)
    }
  }

  val evening = EveningStore(db, ::localNow, EveningLocal(prefs))
  if (launch.workDemo) scope.launch { launch.applyWorkDemo(evening) }
  val sync = IosApp.sync
  val settings =
    SettingsDeps(
      sync = SyncAccess(engine = { sync.engine }, pairFlow = { sync.pairFlow }, scope = IosApp.scope, scanner = { onRead, onCannot, modifier -> QrScannerView(onRead, onCannot, modifier) }),
      evening = evening,
      version = IosSync.appVersion(),
      afterEveningChange = IosApp::refillNotifications,
      startPairing = launch.pair,
    )
  // Syncs with the PC on launch, on coming back to the front, and after changes, once paired.
  sync.start()

  // The screens make room for the keyboard themselves (WindowInsets.safeDrawing includes it), so Compose isn't to
  // slide the whole view up as well.
  return ComposeUIViewController(configure = { onFocusBehavior = OnFocusBehavior.DoNothing }) {
    WaypointApp(todo, lists, notes, waiting, history, find, week, prefs, settings, startPage = launch.startPage, startWithMore = launch.more, openList = launch.list)
  }
}

/** A demo launch starts from nothing: the database file and SQLite's side files go. */
@OptIn(ExperimentalForeignApi::class)
private fun deleteDatabase(place: DatabasePlace) {
  val files = NSFileManager.defaultManager
  for (suffix in listOf("", "-wal", "-shm", "-journal")) {
    val path = place.folder + "/" + WaypointDatabase.FILE_NAME + suffix
    if (files.fileExistsAtPath(path)) files.removeItemAtPath(path, error = null)
  }
}
