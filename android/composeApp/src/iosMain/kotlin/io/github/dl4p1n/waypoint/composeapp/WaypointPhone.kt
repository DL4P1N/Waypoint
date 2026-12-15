package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.composeapp.bedtime.BedtimeModel
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.core.prefs.UserDefaultsKeyValues
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.StoredEveningCalendar
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.notify.NotificationRefill
import io.github.dl4p1n.waypoint.notify.PhoneActions
import io.github.dl4p1n.waypoint.notify.PhoneReminders
import io.github.dl4p1n.waypoint.notify.RefillReport
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTask
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.writeToFile
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationDefaultActionIdentifier
import platform.UserNotifications.UNNotificationDismissActionIdentifier
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * The iPhone app while it runs, with or without its screen: the shared database in the app's Documents folder
 * (waypoint.db, kept across launches), the pages' models, and the notifications set ahead. It's made once, when the
 * app starts ([start], from the Swift app's init, so the notification buttons and the background refresh are ready
 * before launch ends, even when a button wakes the app in the background), and the screen ([MainViewController]) uses
 * the same one.
 *
 * The notifications (To do's reminders and the evening's) are set again when the app opens or comes back (which also
 * sends what's due right now, as EveningStore.checkDue), after any change to what they're made from (the database's
 * tables, the snooze and Skip tonight), after a notification's button, and in a background refresh a few times a day,
 * which keeps a cut-short list coming. Bedtime is gentle: notifications only, nothing is locked.
 */
@OptIn(ExperimentalForeignApi::class)
class WaypointPhone private constructor(val launch: LaunchOptions) {
  private val place = DatabasePlace()
  val db: WaypointDatabase
  val scope = MainScope()

  init {
    if (launch.demo) deleteDatabase(place)
    db = waypointDatabaseBuilder(place).build()
  }

  private val prefs = UserDefaultsKeyValues(NSUserDefaults.standardUserDefaults)
  val todoStore = TodoStore(db, ::localNow)
  val todo = TodoModel(todoStore, scope) { localNow().date }
  val listsStore = ListsStore(db, ::localNow)
  val lists = ListsModel(listsStore, scope)
  val noteStore = NoteStore(db, ::localNow)
  val notes = NotesModel(noteStore, scope)
  val evening = EveningStore(db, ::localNow, EveningLocal(prefs), calendar = StoredEveningCalendar(db))
  val bedtime = BedtimeModel(evening, scope, changed = { requestRefill() })

  private val center = IosNotificationCenter()
  private val refill = NotificationRefill(center, PhoneReminders(db, ::localNow, todoStore), evening, prefs)
  val permission = IosNotificationPermission(center, prefs, scope, answered = { requestRefill(checkDue = true) })
  private val delegate = NotificationDelegate(this)

  /** Pages a tapped notification opens, each once. */
  private val pageChannel = Channel<Page>(Channel.BUFFERED)
  val pages: Flow<Page> = pageChannel.receiveAsFlow()

  private val refills = Channel<Unit>(Channel.CONFLATED)
  private var dueWanted = false
  private var activeObserver: Any? = null

  private fun begin() {
    UNUserNotificationCenter.currentNotificationCenter().delegate = delegate
    registerBackgroundRefresh()
    scope.launch {
      // A test launch's made-up rows go in first, so the first notifications are set from them.
      if (launch.demo || launch.add != null) launch.applyTo(todoStore, todo)
      if (launch.listsDemo) launch.applyTo(listsStore)
      if (launch.notesDemo || launch.notesPlace != null || launch.note != null) launch.applyTo(noteStore, notes)
      if (launch.bedtimeDemo) launch.applyTo(evening)
      bedtime.refresh()
      permission.check()
      requestRefill(checkDue = true)
      scope.launch { NotificationRefill.changes(db).collect { requestRefill() } }
      for (ignored in refills) {
        // Many changes in a row (a sync, a demo) set the list once.
        delay(REFILL_PAUSE_MILLIS)
        val checkDue = dueWanted
        dueWanted = false
        runRefill(checkDue)
      }
    }
    activeObserver =
      NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidBecomeActiveNotification, `object` = null, queue = NSOperationQueue.mainQueue) { _ ->
        scope.launch {
          permission.check()
          bedtime.refresh()
        }
        requestRefill(checkDue = true)
        scheduleBackgroundRefresh()
      }
  }

  /** Sets the notifications again soon; [checkDue] also sends what's due right now. */
  fun requestRefill(checkDue: Boolean = false) {
    if (checkDue) dueWanted = true
    refills.trySend(Unit)
  }

  private suspend fun runRefill(checkDue: Boolean): RefillReport? {
    val report = runCatching { refill.refill(checkDue) }.onFailure { NSLog("Waypoint notifications: refill failed: %@", it.toString()) }.getOrNull() ?: return null
    NSLog("Waypoint notifications: %@", report.describe())
    if (launch.notificationsReport) writeReport(report)
    return report
  }

  /** CI's look at what was set: the report and the waiting ids, in Documents/notifications.txt. */
  private suspend fun writeReport(report: RefillReport) {
    val pending = runCatching { center.pending() }.getOrDefault(emptyList())
    val text = report.describe() + "\n" + pending.joinToString("\n") + "\n"
    NSString.create(string = text).writeToFile(place.folder + "/" + REPORT_FILE, atomically = true, encoding = NSUTF8StringEncoding, error = null)
  }

  /** A notification went out while the app was open: an evening one isn't sent again. */
  internal fun willPresent(notification: UNNotification) {
    scope.launch { refill.shown(notification.request.identifier) }
  }

  /** A notification was tapped, or one of its buttons. [done] is called once it's handled. */
  internal fun respond(response: UNNotificationResponse, done: () -> Unit) {
    val request = response.notification.request
    val id = request.identifier
    val extras = IosNotificationCenter.extras(request.content.userInfo)
    val action = response.actionIdentifier
    scope.launch {
      try {
        when (action) {
          UNNotificationDefaultActionIdentifier -> {
            refill.shown(id)
            extras[PhoneActions.PAGE]?.let(Page::named)?.let { pageChannel.trySend(it) }
          }
          UNNotificationDismissActionIdentifier -> refill.shown(id)
          else -> {
            val reply = refill.answer(action, id, extras)
            NSLog("Waypoint notifications: %@ on %@: %@", action, id, reply ?: "nothing to do")
            bedtime.refresh()
          }
        }
      } catch (e: Throwable) {
        NSLog("Waypoint notifications: %@ failed: %@", action, e.toString())
      } finally {
        done()
      }
    }
  }

  // The background refresh: a few times a day, when the phone allows, the list is set again.

  private fun registerBackgroundRefresh() {
    BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(REFRESH_TASK, usingQueue = null) { task -> task?.let(::runBackgroundRefresh) }
    scheduleBackgroundRefresh()
  }

  private fun runBackgroundRefresh(task: BGTask) {
    scheduleBackgroundRefresh()
    // Both ends run on the main thread, so the task is finished exactly once.
    var finished = false
    fun finish(ok: Boolean) {
      if (finished) return
      finished = true
      task.setTaskCompletedWithSuccess(ok)
    }
    val job: Job = scope.launch { finish(runRefill(checkDue = true) != null) }
    task.setExpirationHandler {
      scope.launch {
        job.cancel()
        finish(false)
      }
    }
  }

  private fun scheduleBackgroundRefresh() {
    val request = BGAppRefreshTaskRequest(identifier = REFRESH_TASK)
    request.setEarliestBeginDate(NSDate.dateWithTimeIntervalSinceNow(REFRESH_EVERY_SECONDS))
    // Refused on the simulator, and when Background App Refresh is off; the list is still set whenever the app opens.
    BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
  }

  companion object {
    /** Also in Info.plist's BGTaskSchedulerPermittedIdentifiers. */
    const val REFRESH_TASK = "io.github.dl4p1n.waypoint.refresh"
    private const val REFRESH_EVERY_SECONDS = 4.0 * 60 * 60
    private const val REFILL_PAUSE_MILLIS = 400L
    const val REPORT_FILE = "notifications.txt"

    private var made: WaypointPhone? = null

    /** The app, made the first time it's asked for. */
    fun get(): WaypointPhone =
      made ?: WaypointPhone(LaunchOptions.read(NSProcessInfo.processInfo.arguments.map { it.toString() })).also {
        made = it
        it.begin()
      }
  }
}

/**
 * The notification center's delegate: a notification that comes while the app is open shows as a banner, as on
 * Android, and a tap or a button goes to [WaypointPhone.respond]. The center holds its delegate weakly, so the phone
 * keeps this one.
 */
@OptIn(ExperimentalForeignApi::class)
internal class NotificationDelegate(private val phone: WaypointPhone) : NSObject(), UNUserNotificationCenterDelegateProtocol {
  override fun userNotificationCenter(
    center: UNUserNotificationCenter,
    willPresentNotification: UNNotification,
    withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
  ) {
    phone.willPresent(willPresentNotification)
    withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList or UNNotificationPresentationOptionSound)
  }

  override fun userNotificationCenter(center: UNUserNotificationCenter, didReceiveNotificationResponse: UNNotificationResponse, withCompletionHandler: () -> Unit) {
    phone.respond(didReceiveNotificationResponse, withCompletionHandler)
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
