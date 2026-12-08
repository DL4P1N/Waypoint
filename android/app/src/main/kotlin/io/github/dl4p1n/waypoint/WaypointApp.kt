package io.github.dl4p1n.waypoint

import android.app.Application
import android.content.Context
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.ui.todo.ListPrefs

/** Holds the one database and repository the app, its alarms and its notifications share. */
class WaypointApp : Application() {
  val database: WaypointDatabase by lazy { WaypointDatabase.open(this) }

  val repository: TodoRepository by lazy { TodoRepository(database, TodoRepository.systemNow) }

  val settings: Settings by lazy { Settings(getSharedPreferences("settings", MODE_PRIVATE)) }

  companion object {
    fun of(context: Context): WaypointApp = context.applicationContext as WaypointApp
  }
}

/** The few choices the app remembers. Nothing here is tracked or sent anywhere. */
class Settings(private val prefs: android.content.SharedPreferences) : ListPrefs {
  override var hideDone: Boolean
    get() = prefs.getBoolean("hide_done", false)
    set(value) = prefs.edit().putBoolean("hide_done", value).apply()

  /** Set once the first-run note about notifications has been answered or skipped. */
  var setupSeen: Boolean
    get() = prefs.getBoolean("setup_seen", false)
    set(value) = prefs.edit().putBoolean("setup_seen", value).apply()

  /** Set once the note saying reminders may come a little late has been shown. */
  var inexactNoted: Boolean
    get() = prefs.getBoolean("inexact_noted", false)
    set(value) = prefs.edit().putBoolean("inexact_noted", value).apply()
}
