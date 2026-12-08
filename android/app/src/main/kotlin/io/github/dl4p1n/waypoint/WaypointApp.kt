package io.github.dl4p1n.waypoint

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.alarms.ReminderAlarms
import io.github.dl4p1n.waypoint.alarms.ReminderNotifier
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.ui.todo.ListPrefs
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds the one database and repository the app, its alarms and its notifications share. */
class WaypointApp : Application() {
  val database: WaypointDatabase by lazy { WaypointDatabase.open(this) }

  val alarms: ReminderAlarms by lazy { ReminderAlarms(this) { repository.nextReminderAt() } }

  val repository: TodoRepository by lazy { TodoRepository(database, TodoRepository.systemNow, alarms) }

  val notifier: ReminderNotifier by lazy { ReminderNotifier(this) }

  val settings: Settings by lazy { Settings(getSharedPreferences("settings", MODE_PRIVATE)) }

  /** The messages every screen shows on To do's bar. */
  val messages = MessageBus()

  /** Work that outlives a screen or a broadcast, such as sending reminders. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /** Sends any reminders that are due, missed ones included. Firing them sets the alarm for the next. */
  suspend fun catchUp() {
    val fired = repository.fireDue()
    notifier.show(fired, repository.now().toLocalDate())
  }

  companion object {
    fun of(context: Context): WaypointApp = context.applicationContext as WaypointApp
  }
}

/** The few choices the app remembers. Nothing here is tracked or sent anywhere. */
class Settings(private val prefs: SharedPreferences) : ListPrefs {
  override var hideDone: Boolean
    get() = prefs.getBoolean("hide_done", false)
    set(value) = prefs.edit().putBoolean("hide_done", value).apply()

  /** To do's filter picked last, by its id, or null for All. */
  override var filterId: Long?
    get() = prefs.getLong("todo_filter", 0L).takeIf { it != 0L }
    set(value) = prefs.edit().putLong("todo_filter", value ?: 0L).apply()

  /** The setup card: null until To do first opens, then "showing" or "done". */
  override var setupCard: String?
    get() = prefs.getString("todo_setup_card", null)
    set(value) = prefs.edit().putString("todo_setup_card", value).apply()

  /** Set once the note asking to allow notifications has been answered or skipped. */
  var notificationsAnswered: Boolean
    get() = prefs.getBoolean("notifications_answered", false)
    set(value) = prefs.edit().putBoolean("notifications_answered", value).apply()

  /** Set once the note asking to allow exact alarms has been answered or skipped. */
  var exactAlarmsAnswered: Boolean
    get() = prefs.getBoolean("exact_alarms_answered", false)
    set(value) = prefs.edit().putBoolean("exact_alarms_answered", value).apply()

  /** Set once the note saying reminders may come a little late has been shown. */
  var inexactNoted: Boolean
    get() = prefs.getBoolean("inexact_noted", false)
    set(value) = prefs.edit().putBoolean("inexact_noted", value).apply()
}
