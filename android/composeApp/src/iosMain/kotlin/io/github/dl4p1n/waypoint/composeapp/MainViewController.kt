package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIViewController

/**
 * The iPhone app's root screen. Swift calls this as `MainViewControllerKt.MainViewController()`. It opens the shared
 * database in the app's Documents folder (waypoint.db, kept across launches), and keeps it and the pages' models (To
 * do, Lists, Notes) for as long as the app runs.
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
  val noteStore = NoteStore(db, ::localNow)
  val notes = NotesModel(noteStore, scope)
  if (launch.notesDemo || launch.notesPlace != null || launch.note != null) scope.launch { launch.applyTo(noteStore, notes) }

  // The screens make room for the keyboard themselves (WindowInsets.safeDrawing includes it), so Compose isn't to
  // slide the whole view up as well.
  return ComposeUIViewController(configure = { onFocusBehavior = OnFocusBehavior.DoNothing }) {
    WaypointApp(todo, lists, notes, startWithPageList = launch.pages, startPage = launch.startPage, openList = launch.list)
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
