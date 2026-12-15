package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.composeapp.budget.BankProfilesSource
import io.github.dl4p1n.waypoint.composeapp.find.FindModel
import io.github.dl4p1n.waypoint.composeapp.history.HistoryModel
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.week.CalendarRulesFile
import io.github.dl4p1n.waypoint.composeapp.week.WeekPicks
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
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
 * do, Week, Lists, Notes, Waiting on, History, Find, Budget) for as long as the app runs. Week reads the calendar rules shared with the PC
 * (CalendarRulesFile, written from shared/calendar/runtime/rules.json at build time) and remembers its filter in
 * NSUserDefaults.
 */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController {
  val launch = LaunchOptions.read(NSProcessInfo.processInfo.arguments.map { it.toString() })
  val place = DatabasePlace()
  if (launch.demo) deleteDatabase(place)

  val db = waypointDatabaseBuilder(place).build()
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
  // Budget reads the bank profiles the PC sends through sync (none yet; see BankProfilesSource). Bank rows only come
  // through sync too: the iPhone talks to no bank.
  val budgetStore = BudgetStore(db, ::localNow, TimeZone.currentSystemDefault(), BankProfilesSource.profiles(db))
  // Budget reads the database as it changes, so the made-up budget shows as soon as it's in.
  if (launch.budgetDemo) scope.launch { launch.applyTo(budgetStore) }
  val budget = BudgetModel(budgetStore, scope)
  val find = FindModel(FindStore(db, listsStore, readPurchases = budgetStore::purchaseSearch), scope)
  // Find types its words once the made-up items are in, so it finds them.
  if (launch.moreDemo || launch.find != null) {
    scope.launch {
      launch.applyTo(db, store, waitingStore)
      launch.applyTo(find)
    }
  }

  // The screens make room for the keyboard themselves (WindowInsets.safeDrawing includes it), so Compose isn't to
  // slide the whole view up as well.
  var screen: UIViewController? = null
  val picker = DocumentStatementPicker { screen }
  return ComposeUIViewController(configure = { onFocusBehavior = OnFocusBehavior.DoNothing }) {
    WaypointApp(todo, lists, notes, waiting, history, find, week, budget, prefs, startPage = launch.startPage, startWithMore = launch.more, openList = launch.list, statementPicker = picker)
  }.also { screen = it }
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
