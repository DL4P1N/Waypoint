package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.budget.DateOrders
import io.github.dl4p1n.waypoint.composeapp.bedtime.BedtimeModel
import io.github.dl4p1n.waypoint.composeapp.budget.BankProfilesSource
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.backup.PhoneBackups
import io.github.dl4p1n.waypoint.backup.iosPhoneBackups
import io.github.dl4p1n.waypoint.backup.putWaitingRestoreInPlace
import io.github.dl4p1n.waypoint.composeapp.settings.BackupAccess
import io.github.dl4p1n.waypoint.composeapp.settings.SettingsDeps
import io.github.dl4p1n.waypoint.composeapp.theme.LookChoice
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.composeapp.settings.SyncAccess
import io.github.dl4p1n.waypoint.composeapp.sync.IosSync
import io.github.dl4p1n.waypoint.composeapp.sync.QrScannerView
import io.github.dl4p1n.waypoint.composeapp.find.FindModel
import io.github.dl4p1n.waypoint.composeapp.history.HistoryModel
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.week.CalendarRulesFile
import io.github.dl4p1n.waypoint.composeapp.week.WeekPicks
import io.github.dl4p1n.waypoint.calendar.CalendarMatching
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.EventMatches
import io.github.dl4p1n.waypoint.calendar.LeaveSettings
import io.github.dl4p1n.waypoint.calendar.ScheduleStore
import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.calendar.SyncedEvents
import io.github.dl4p1n.waypoint.calendar.links.CalendarFetcher
import io.github.dl4p1n.waypoint.calendar.links.CalendarFollow
import io.github.dl4p1n.waypoint.calendar.links.CalendarLinkReader
import io.github.dl4p1n.waypoint.calendar.links.FileLinkStore
import io.github.dl4p1n.waypoint.composeapp.settings.CalendarAccess
import io.github.dl4p1n.waypoint.core.calendar.WindowsZones
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import io.github.dl4p1n.waypoint.sync.engine.iosSyncFolder
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.StoredEveningCalendar
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.sessions.SessionStore
import io.github.dl4p1n.waypoint.suggest.ItemRefs
import io.github.dl4p1n.waypoint.suggest.SuggestionAround
import io.github.dl4p1n.waypoint.suggest.SuggestionModel
import io.github.dl4p1n.waypoint.suggest.SuggestionStore
import io.github.dl4p1n.waypoint.spots.SpotModel
import io.github.dl4p1n.waypoint.spots.SpotStore
import io.github.dl4p1n.waypoint.evening.StoreSyncedPrefs
import io.github.dl4p1n.waypoint.find.FindStore
import io.github.dl4p1n.waypoint.find.findEvents
import io.github.dl4p1n.waypoint.history.HistoryStore
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.notify.CalendarPhoneReminders
import io.github.dl4p1n.waypoint.notify.LeavePhoneReminders
import io.github.dl4p1n.waypoint.notify.MoneyNotices
import io.github.dl4p1n.waypoint.notify.NotificationRefill
import io.github.dl4p1n.waypoint.notify.PhoneActions
import io.github.dl4p1n.waypoint.notify.PhoneReminders
import io.github.dl4p1n.waypoint.notify.RefillReport
import io.github.dl4p1n.waypoint.todo.TodoCalendar
import io.github.dl4p1n.waypoint.filters.FilterStore
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import io.github.dl4p1n.waypoint.todo.SharedIn
import io.github.dl4p1n.waypoint.todo.WidgetChecks
import io.github.dl4p1n.waypoint.todo.WidgetSnapshot
import io.github.dl4p1n.waypoint.look.Look
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import io.github.dl4p1n.waypoint.week.WeekModel
import io.github.dl4p1n.waypoint.week.WeekStore
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTask
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileManager
import platform.Foundation.NSLocale
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.writeToFile
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidFinishLaunchingNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIApplicationWillTerminateNotification
import platform.UIKit.UIViewController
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
import platform.darwin.dispatch_get_main_queue

/**
 * The iPhone app while it runs, with or without its screen: the shared database in the app's Documents folder
 * (waypoint.db, kept across launches), the pages' models, and the notifications set ahead. It's made once, when the
 * app starts ([start], from the Swift app's init, so the notification buttons and the background refresh are ready
 * before launch ends, even when a button wakes the app in the background), and the screen ([MainViewController]) uses
 * the same one.
 *
 * The notifications (To do's reminders, the evening's, the calendar's and Time to leave) are set again when the app opens or comes back (which also
 * sends what's due right now, as EveningStore.checkDue), after any change to what they're made from (the database's
 * tables, the snooze and Skip tonight), after a notification's button, and in a background refresh a few times a day,
 * which keeps a cut-short list coming. Bedtime is gentle: notifications only, nothing is locked.
 */
@OptIn(ExperimentalForeignApi::class)
class WaypointPhone private constructor(val launch: LaunchOptions) {
  private val place = DatabasePlace()
  val db: WaypointDatabase
  private val restoredAtStart: Boolean
  /** The app's work. What fails in it is written down ([CrashLog]) and the rest goes on. */
  val scope = MainScope() + CrashLog.handler

  init {
    StartupSteps.step("putting the app together: $launch")
    if (launch.demo) {
      StartupSteps.step("deleting the database for a demo launch")
      deleteDatabase(place)
    }
    // A restore made over damaged data waits for a start, since the file can't change while the app has it open.
    restoredAtStart = !launch.demo && putWaitingRestoreInPlace(place)
    if (restoredAtStart) StartupSteps.step("a restore that was waiting went in")
    StartupSteps.step("opening the database")
    db = waypointDatabaseBuilder(place).build()
    StartupSteps.step("database made")
  }

  /** Small choices kept on the phone (NSUserDefaults): Week's filter, the evening's sent stages and switches. */
  val prefs: KeyValues = KeyValues()
  val todoStore = TodoStore(db, ::localNow)
  private val doseStore = DoseStore(db, ::localNow, todoStore)
  // Week reads the calendar rules shared with the PC (CalendarRulesFile, written from
  // shared/calendar/runtime/rules.json at build time) and remembers its filter in [prefs].
  private val calendarRules = GuessRules.fromJson(CalendarRulesFile.RULES_JSON)

  /** What is this? and Remind me before for a calendar event's series, on Week and To do, synced to the PC and Android. */
  val corrections = SeriesCorrections(db, calendarRules, ::localNow, afterChange = { requestRefill() })

  /** One at a time: opening the app and a background refresh at once would both read a shared text and add it twice. */
  private val takingChecks = Mutex()

  /**
   * Calendar links this phone reads itself (Settings, Calendar links), as Android does: only the addresses the user
   * pasted, only while Read calendar links is on, an hour apart at most. The links are kept in a file of their own
   * that's in no backup, never in the database, so they never sync and are never logged. A typed item that stands in
   * for an event follows it to a new day through To do's own save, which plans its reminders again.
   */
  val calendarLinks: CalendarLinkReader =
    CalendarLinkReader(
      db,
      FileLinkStore(fileTextStorage(calendarLinksFile())),
      CalendarFetcher(UrlSessionHttp()),
      calendarRules,
      WindowsZones.fromJson(CalendarRulesFile.ZONES_JSON),
      corrections,
      { Clock.System.now() },
      TimeZone::currentSystemDefault,
      itemMoved = { id, date -> todoStore.find(id)?.let { todoStore.update(it.copy(dueDate = date.toString())) } },
      afterChange = { matchEvents() },
    )

  // The events of a calendar with no link here are the PC's, which sync brings ([bringInEvents]).
  private val events = SyncedEvents(db, corrections, { Clock.System.now() }, TimeZone::currentSystemDefault, readHere = { calendarLinks.readHere() })
  private val matches = EventMatches(db, CalendarMatching(EventGuesser(calendarRules)), ::localNow, TimeZone::currentSystemDefault)
  private val weekStore = WeekStore(db, calendarRules, ::localNow, TimeZone::currentSystemDefault, sendDone = events::sendDone)
  val week = WeekModel(weekStore, scope, pickedFilterId = WeekPicks.filterId(prefs))

  /** The calendars' events as To do has them, which Home, Up next's widget and Find show too. */
  private val todoCalendar = TodoCalendar(weekStore, corrections, matches, TimeZone::currentSystemDefault)
  private val waitingStore = WaitingStore(db, ::localNow)

  val listsStore = ListsStore(db, ::localNow)

  // Budget reads the bank profiles the PC sends through sync, from sync's private rows, again after each sync that
  // brings new ones (BankProfilesSource; [sync] is only asked for once the page reads them). Bank rows only come
  // through sync too: the iPhone talks to no bank. These types are written out because budget, sync and the
  // notifications refer to each other, which the compiler cannot work out by itself.
  val budgetStore: BudgetStore = BudgetStore(db, ::localNow, TimeZone::currentSystemDefault, BankProfilesSource.profiles { sync.privateRows }, ::monthFirstRegion)

  // To do has the PC's filters and the Waiting on entry, and remembers Hide done and its filter (which Week shares).
  val todo = TodoModel(todoStore, doseStore, scope, todoCalendar, filters = FilterStore(db, ::localNow), waiting = waitingStore, prefs = prefs, lists = listsStore, budget = budgetStore) { localNow().date }
  val lists = ListsModel(listsStore, scope)

  /** The regular schedule and calendar commitments from [day] on, for Home's next figure. */
  fun commitmentsFrom(day: LocalDate): Flow<Commitments> = weekStore.observeCommitments(day)
  val noteStore = NoteStore(db, ::localNow)
  val notes = NotesModel(noteStore, scope)
  val waiting = WaitingModel(waitingStore, scope) { localNow().date }
  // History remembers its view between launches, under Android's key.
  val history = HistoryModel(HistoryStore(db, todoStore), scope, prefs)
  val budget = BudgetModel(budgetStore, scope)
  val find = FindModel(FindStore(db, listsStore, readPurchases = budgetStore::purchaseSearch, events = { findEvents(db, localNow().date, TimeZone.currentSystemDefault()) }), scope)
  private val spotStore = SpotStore(db, ::localNow)
  val evening: EveningStore =
    EveningStore(
      db,
      ::localNow,
      EveningLocal(prefs),
      calendar = StoredEveningCalendar(db),
      lastSpotSaved = spotStore::lastSaved,
      working = spotStore::workingOn,
      budget = { budgetStore.current() },
    )
  val bedtime = BedtimeModel(evening, scope, changed = { requestRefill() })

  /** Save my spot. Saving one checks it off tonight's list, and quiets tonight's reminder to. */
  val spots = SpotModel(spotStore, scope, saved = { bedtime.refresh() })

  /** What's been passed on for today or for now, and what's been learned, for To do's suggestion. */
  private val suggestionStore = SuggestionStore(db, prefs)

  /**
   * Start sessions: Start now on a To do row, and the card on Home and To do. Did it on a step is To do's own Done.
   * Pausing one says "not now" to its task, so the suggestion leaves it be for a quarter of an hour.
   */
  private val sessionStore =
    // Its check-in is a notification set ahead (NotificationRefill), which the table's own changes set again.
    SessionStore(db, ::localNow, finish = { id -> todoStore.finish(id); requestRefill() }, onPause = { id, now -> suggestionStore.decline(ItemRefs.of(id), now) })
  val sessions = SessionModel(sessionStore, scope, ::localNow, say = { todo.say(it) })

  /** The suggestion at the top of To do, with I have 15 minutes and Low energy. */
  val suggestion = SuggestionModel(todoStore, suggestionStore, sessions, SuggestionAround(db, evening::shiftsOn, { evening.bedtimeSchedule() }), scope, say = { todo.say(it) })

  /**
   * PC sync (see [IosSync]): a job on the background refresh, which is asked for every 15 minutes while paired. A sync
   * that merged something in sets the notifications again.
   */
  val sync: IosSync =
    IosSync(
      db,
      scope,
      afterSync = { summary ->
        // Items finished or deleted on the PC: their reminders leave the phone's list now, as Android cancels them.
        if (summary.itemsClosed.isNotEmpty()) runCatching { refill.clearClosed() }.onFailure { CrashLog.record("Clearing finished reminders failed", it) }
        // The PC's calendar events go in first, so the notifications (a background refresh's too) are set with them.
        if (summary.written.any { it.substringBefore('/') in SyncedEvents.TABLES }) {
          bringInEvents()
          // A calendar this phone reads itself is typed again by what came (its Usually, a correction), as on Android.
          guarded("Applying synced calendar changes failed") { calendarLinks.afterSync(summary.written) }
        }
        requestRefill()
      },
      pairingChanged = { scope.launch { scheduleBackgroundRefresh() } },
    )

  /** The screen the document pickers open over, set once it's made (MainViewController). */
  var pickerHost: () -> UIViewController? = { null }

  /**
   * Back up now, Restore a backup and the daily copies, in Android's file, so a backup moves between the phones (see
   * PhoneBackups). A restore keeps the pairing, as on Android: sync's cursors start over, and the notifications are
   * set again from the restored rows. The pages read the database as it changes, so they show the restored rows.
   */
  val backups: PhoneBackups =
    iosPhoneBackups(db, place, prefs, IosSync.appVersion(), syncSchema = { sync.schemaForRestore() }, syncDevice = { sync.pairedDevice() }) {
      runCatching { sync.afterRestore() }.onFailure { CrashLog.record("Resetting sync after a restore failed", it) }
      requestRefill()
    }

  private val backupFiles = DocumentBackupFiles { pickerHost() }

  /** What the Settings page reads and changes: sync, with the camera for pairing, work hours and the summaries. */
  val settings =
    SettingsDeps(
      sync = SyncAccess(engine = { sync.engine }, pairFlow = { sync.pairFlow }, scope = scope, scanner = { onRead, onCannot, modifier -> QrScannerView(onRead, onCannot, modifier) }, askForLocalNetwork = sync::askForLocalNetwork),
      evening = evening,
      version = IosSync.appVersion(),
      afterEveningChange = { requestRefill() },
      startPairing = launch.pair,
      look = LookChoice(prefs, shown = launch.background?.let(Backgrounds::find), synced = StoreSyncedPrefs { evening }, scope = scope),
      leave = LeaveSettings(db),
      schedule = ScheduleStore(db, ::localNow),
      backup = BackupAccess(backups, scope, export = backupFiles::export, pick = backupFiles::pick, forgetPicked = backupFiles::forgetPicked),
      calendars = CalendarAccess(calendarLinks, scope, afterChange = { requestRefill() }),
    )

  private val center = IosNotificationCenter()
  // Calendar events' reminders by type and Remind me before (set on any device, synced) and Time to leave for classes,
  // exams and appointments with minutes to get there go in with To do's and the evening's, counted alike in the 64.
  // With Time to leave set here, an appointment that has it gets that instead of its 30 minutes before, as on Android.
  private val refill: NotificationRefill =
    NotificationRefill(
      center,
      PhoneReminders(db, ::localNow, todoStore, doseStore),
      evening,
      prefs,
      calendar = CalendarPhoneReminders(db, calendarRules, leaveAlerts = true, zone = TimeZone::currentSystemDefault),
      leave = LeavePhoneReminders(db, TimeZone::currentSystemDefault),
      money = MoneyNotices(budgetStore, evening, prefs),
      sessions = sessionStore::forCheckIns,
    )
  val permission = IosNotificationPermission(center, prefs, scope, answered = { requestRefill(checkDue = true) })
  private val delegate = NotificationDelegate(this)

  /** Pages a tapped notification opens, each once. */
  private val pageChannel = Channel<Page>(Channel.BUFFERED)
  val pages: Flow<Page> = pageChannel.receiveAsFlow()

  private val refills = Channel<Unit>(Channel.CONFLATED)
  private var dueWanted = false
  private var activeObserver: Any? = null

  private fun begin() {
    StartupSteps.step("models made; setting the notification delegate")
    UNUserNotificationCenter.currentNotificationCenter().delegate = delegate
    if (!launch.noSync) addRefreshJob("sync") { sync.syncIfPaired() }
    // The day's copy too: an app that is only ever resumed never starts again, and starting was its one chance.
    if (!launch.demo) addRefreshJob("daily backup") { backups.backUpIfDue() }
    // Calendar links that are due, while Read calendar links is on. With it off this makes no connection.
    addRefreshJob("calendar links") { readCalendars() }
    // Rows checked off on the widget, and text shared from other apps, while the app was away.
    addRefreshJob("widget checks") { takeWidgetChecks() }
    StartupSteps.step("registering the background refresh")
    registerBackgroundRefresh()
    watchAppState()
    scope.launch {
      // A test launch's made-up rows go in first, so the first notifications are set from them.
      step("the test launch's rows") { seedTestLaunch() }
      // What follows a restore that went in at this start: sync's cursors start over before sync does, and the
      // notifications are set from the restored rows.
      step("after a restore that waited for this start") { backups.finishRestore(restoredAtStart) }
      // The day's copy on the phone, as on Android, once a day while it's on. A demo launch keeps none.
      if (!launch.demo) step("the daily backup") { backups.backUpIfDue() }
      // Syncs with the PC on launch, on coming back to the front, and after changes, once paired.
      if (launch.noSync) StartupSteps.step("sync left off (${LaunchOptions.NO_SYNC})") else step("sync") { sync.start() }
      bedtime.refresh()
      step("notification access") { permission.check() }
      StartupSteps.step("notification access checked: ask=${permission.shouldAsk.value}")
      requestRefill(checkDue = true)
      scope.launch { NotificationRefill.changes(db).collect { requestRefill() } }
      scope.launch { step("the widget's rows") { watchWidget() } }
      scope.launch { step("the PC's calendar events") { events.changes().conflate().collect { bringInEvents() } } }
      scope.launch { step("matching typed items to calendar events") { db.invalidationTracker.createFlow("items").conflate().collect { matchEvents() } } }
      scope.launch { watchMidnight() }
      scope.launch { step("calendar links") { startCalendars() } }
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
        // An exception in a block the system calls would end the app at once, so nothing gets out of this one.
        try {
          scope.launch {
            permission.check()
            takeWidgetChecks()
            bedtime.refresh()
            sessions.refresh()
            suggestion.refresh()
            // The day's copy, when today has none yet: the app can stay in memory for days without starting again.
            if (!launch.demo) backups.backUpIfDue()
            readCalendars()
          }
          // Back after midnight: Budget and Home's money read the new day now, not at the next minute's look.
          budget.checkDay()
          // To do's date and groups, Waiting on's follow-ups and Week's week are only worked out when a row changes.
          checkDay()
          requestRefill(checkDue = true)
          scheduleBackgroundRefresh()
        } catch (e: Throwable) {
          CrashLog.record("Coming back to the front failed", e)
        }
      }
  }

  /**
   * The app's comings and goings, for [StartupSteps]: a launch the system ends shows whether the app was sent to the
   * back, warned about memory or told it was ending first.
   */
  private fun watchAppState() {
    val center = NSNotificationCenter.defaultCenter
    for ((name, what) in listOf(
      UIApplicationDidFinishLaunchingNotification to "launch finished",
      UIApplicationDidBecomeActiveNotification to "app active",
      UIApplicationWillResignActiveNotification to "app no longer active",
      UIApplicationDidEnterBackgroundNotification to "app in the back",
      UIApplicationWillEnterForegroundNotification to "app coming to the front",
      UIApplicationDidReceiveMemoryWarningNotification to "memory warning",
      UIApplicationWillTerminateNotification to "app ending",
    )) {
      appStateObservers += center.addObserverForName(name, `object` = null, queue = NSOperationQueue.mainQueue) { _ -> StartupSteps.step(what) }
    }
  }

  /** The pages that keep today's date look at it again: back at the front, or open past midnight. */
  private fun checkDay() {
    todo.checkDay()
    waiting.checkDay()
    week.checkDay()
    settings.checkDay()
  }

  /**
   * With the app open past midnight, a dose whose day just ended moves on then, as Android's does (NotificationRefill),
   * and To do, Waiting on and Week move to the new day.
   */
  private suspend fun watchMidnight() {
    var day = localNow().date
    while (true) {
      delay(MIDNIGHT_LOOK_MILLIS)
      val today = localNow().date
      if (today != day) {
        requestRefill()
        checkDay()
      }
      day = today
    }
  }

  private val appStateObservers = ArrayList<Any>()

  /** One part of starting up; one that fails is written down and the rest still starts. */
  private suspend fun step(what: String, block: suspend () -> Unit) {
    StartupSteps.step("starting $what")
    try {
      block()
      StartupSteps.step("started $what")
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      CrashLog.record("Starting $what failed", e)
    }
  }

  /** A test launch's made-up rows and picks (see [LaunchOptions]). */
  private suspend fun seedTestLaunch() {
    if (launch.demo || launch.add != null || launch.doseDemo || launch.edit != null) launch.applyTo(todoStore, todo)
    launch.start?.let { title -> todoStore.observe().first().firstOrNull { it.title == title && !it.done }?.let { sessions.start(it.id) } }
    if (launch.listsDemo) launch.applyTo(listsStore)
    if (launch.notesDemo || launch.notesPlace != null || launch.note != null) launch.applyTo(db, noteStore, notes)
    // Week reads the database as it changes, so the made-up week shows as soon as it's in.
    if (launch.weekDemo) launch.applyTo(db)
    // Budget reads the database as it changes, so the made-up budget shows as soon as it's in.
    if (launch.budgetDemo) launch.applyTo(budgetStore)
    // Find types its words once the made-up items are in, so it finds them.
    if (launch.moreDemo || launch.find != null) {
      launch.applyTo(db, todoStore, waitingStore)
      launch.applyTo(find)
    }
    if (launch.bedtimeDemo) launch.applyTo(evening)
    if (launch.workDemo) launch.applyWorkDemo(evening)
    if (launch.leaveDemo) launch.applyLeaveDemo(db)
  }

  /** Puts the PC's calendar events, as sync last brought them, where the pages and notifications read them. */
  private suspend fun bringInEvents() {
    guarded("Bringing in the PC's calendar events failed") { events.refresh() }
    matchEvents()
  }

  /**
   * Calendar links when the app starts: links of calendars deleted for good are forgotten, a test launch's link is
   * added as if pasted, what's due is read, and To do says when a read moved a typed item with its event (with Undo).
   */
  private suspend fun startCalendars() {
    guarded("Forgetting deleted calendars' links failed") { calendarLinks.forgetDeleted() }
    launch.calendarLink?.let { link ->
      val reply = runCatching { calendarLinks.addLink(link.value) }.getOrNull()
      StartupSteps.step("the test launch's calendar link: ${if (reply?.ok == true) "added" else "not added"}")
    }
    scope.launch {
      calendarLinks.follows.collect { follows -> todo.say(CalendarFollow.message(follows, localNow().date)) { calendarLinks.keepDates(follows) } }
    }
    readCalendars()
  }

  /** Reads the calendar links that are due. Nothing is fetched while Read calendar links is off. */
  private suspend fun readCalendars() = guarded("Reading calendar links failed") { calendarLinks.refresh() }

  /** A typed item and a calendar event that are the same show once, as the typed item, as on Android. */
  private suspend fun matchEvents() = guarded("Matching typed items to calendar events failed") { matches.matchTypedItems() }

  /** Runs [block] off the main thread; a failure is written down and what follows goes on. */
  private suspend fun guarded(failed: String, block: suspend () -> Unit) {
    try {
      withContext(Dispatchers.Default) { block() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      CrashLog.record(failed, e)
    }
  }

  /** Sets the notifications again soon; [checkDue] also sends what's due right now. */
  fun requestRefill(checkDue: Boolean = false) {
    if (checkDue) dueWanted = true
    refills.trySend(Unit)
  }

  /** Bumped after each refill (on opening, coming back, a sync, the background refresh), so the widget's day moves on. */
  private val widgetTicks = MutableStateFlow(0)

  /**
   * The Up next widget's rows ([WidgetSnapshot]), worked out again whenever the items, the calendars' events or the
   * picked look change, and after each refill; [WidgetBridge] writes them for the widget when they differ.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private suspend fun watchWidget() {
    val look = settings.look
    val looks: Flow<Look> = if (look == null) flowOf(Look()) else combine(look.background, look.accent) { background, accent -> Look(background, accent) }
    // The events are picked for a day, so a new day reads its own.
    val days = widgetTicks.map { localNow().date }.distinctUntilChanged()
    days
      .flatMapLatest { day -> combine(todoStore.observe(), todoCalendar.rows(day), looks) { rows, events, picked -> WidgetSnapshot.of(rows, day, picked, events) } }
      .collect { WidgetBridge.publish(it) }
  }

  /**
   * Marks done the rows checked off on the widget ([WidgetChecks]), each as its box on To do would, so the Undo bar
   * and the reminders follow. A row that's gone or already done is dropped. Then adds what was shared from other apps.
   */
  private suspend fun takeWidgetChecks() = takingChecks.withLock {
    try {
      // On the main thread, as all of WidgetBridge is.
      withContext(Dispatchers.Main) {
        val names = WidgetBridge.checks()
        if (names.isNotEmpty()) {
          val rows = todo.state.first { it.loaded }.groups.flatMap { it.rows }
          WidgetChecks.toFinish(names, rows).forEach { todo.toggleDone(it) }
          WidgetBridge.clearChecks(names)
        }
        // Text shared from another app (SharedIn), each a plain task.
        val shared = WidgetBridge.sharedIn()
        if (shared.isNotEmpty()) {
          val titles = shared.mapNotNull { SharedIn.title(it.second) }
          titles.forEach { todoStore.add(ItemEntity(kind = ItemKind.Task.name, title = it)) }
          WidgetBridge.clearShared(shared.map { it.first })
          if (titles.isNotEmpty()) todo.say(SharedIn.added(titles.size))
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      CrashLog.record("Taking in the widget's checks failed", e)
    }
  }

  private suspend fun runRefill(checkDue: Boolean): RefillReport? {
    widgetTicks.value++
    StartupSteps.step("setting the notifications (checkDue=$checkDue)")
    val report = runCatching { refill.refill(checkDue) }.onFailure { CrashLog.record("Setting the notifications failed", it) }.getOrNull() ?: return null
    StartupSteps.step("notifications set: ${report.describe()}")
    appLog("Waypoint notifications: ${report.describe()}")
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
            // One of the budget's opens Budget at what it's about.
            extras[PhoneActions.SECTION]?.let { name -> BudgetSection.entries.firstOrNull { it.name == name } }?.let(budget::select)
            extras[PhoneActions.PAGE]?.let(Page::named)?.let { pageChannel.trySend(it) }
          }
          UNNotificationDismissActionIdentifier -> refill.shown(id)
          // Opens the app on the form, over To do, as Android's button does.
          PhoneActions.BEDTIME_SAVE_SPOT -> {
            refill.shown(id)
            pageChannel.trySend(Page.Todo)
            spots.open { todo.say(it) }
          }
          else -> {
            val reply = refill.answer(action, id, extras)
            appLog("Waypoint notifications: $action on $id: ${reply ?: "nothing to do"}")
            bedtime.refresh()
            sessions.refresh()
            // The phone stops the app soon after done(), so the PC hears of the answer now, not at the next opening.
            if (!launch.noSync && withTimeoutOrNull(ANSWER_SYNC_MILLIS) { sync.syncIfPaired() } == true) runRefill(checkDue = false)
          }
        }
      } catch (e: Throwable) {
        CrashLog.record("The notification's $action failed", e)
      } finally {
        done()
      }
    }
  }

  // The background refresh: a few times a day, when the phone allows, the notifications are set again and every other
  // job in [refreshJobs] runs. This is the app's one BGAppRefreshTask (iOS allows one handler per identifier); other
  // background work, such as sync, adds itself with [addRefreshJob] rather than registering its own task.

  private val refreshJobs = ArrayList<Pair<String, suspend () -> Unit>>()

  /**
   * Adds [job] to the background refresh, after the notifications are set. [name] is for the log. Each job gets what's
   * left of the refresh's time, one after another; one that fails doesn't stop the rest. Add it when the app starts.
   */
  fun addRefreshJob(name: String, job: suspend () -> Unit) {
    refreshJobs += name to job
  }

  private fun registerBackgroundRefresh() {
    // On the main queue, as the app's other work, so the task below is finished exactly once.
    BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(REFRESH_TASK, usingQueue = dispatch_get_main_queue()) { task ->
      try {
        task?.let(::runBackgroundRefresh)
      } catch (e: Throwable) {
        CrashLog.record("The background refresh failed to start", e)
        task?.setTaskCompletedWithSuccess(false)
      }
    }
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
    val job: Job =
      scope.launch {
        var ok = runRefill(checkDue = true) != null
        for ((name, work) in refreshJobs.toList()) {
          try {
            work()
          } catch (e: CancellationException) {
            throw e
          } catch (e: Throwable) {
            ok = false
            appLog("Waypoint background refresh: $name failed: $e")
          }
        }
        // The jobs may have brought something in, and the phone stops the app as soon as the task is finished, before
        // the refill a sync asks for has had its turn. So they're set again here, or a reminder made on the PC waits.
        if (runRefill(checkDue = false) == null) ok = false
        finish(ok)
      }
    task.setExpirationHandler {
      scope.launch {
        job.cancel()
        finish(false)
      }
    }
  }

  private fun scheduleBackgroundRefresh() {
    val request = BGAppRefreshTaskRequest(identifier = REFRESH_TASK)
    // Every 15 minutes at most while paired with the PC, as Android syncs; otherwise a few times a day is plenty.
    request.setEarliestBeginDate(NSDate.dateWithTimeIntervalSinceNow(if (sync.pairedNow()) SYNC_EVERY_SECONDS else REFRESH_EVERY_SECONDS))
    // Refused on the simulator, and when Background App Refresh is off; the list is still set whenever the app opens.
    StartupSteps.step("asking for the background refresh")
    val asked = BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
    StartupSteps.step("background refresh asked for: ${if (asked) "accepted" else "refused"}")
  }

  companion object {
    /** Also in Info.plist's BGTaskSchedulerPermittedIdentifiers. */
    const val REFRESH_TASK = "io.github.dl4p1n.waypoint.refresh"
    private const val REFRESH_EVERY_SECONDS = 4.0 * 60 * 60
    private const val SYNC_EVERY_SECONDS = 15.0 * 60
    private const val REFILL_PAUSE_MILLIS = 400L

    /** How long a notification's button waits for the PC to hear of it. */
    private const val ANSWER_SYNC_MILLIS = 8_000L
    private const val MIDNIGHT_LOOK_MILLIS = 60_000L
    const val REPORT_FILE = "notifications.txt"

    private var made: WaypointPhone? = null

    /** The app, made the first time it's asked for. */
    fun get(): WaypointPhone {
      made?.let { return it }
      // First, so even a failure while the app is put together is written down.
      CrashLog.install()
      StartupSteps.step("starting")
      return WaypointPhone(LaunchOptions.read(NSProcessInfo.processInfo.arguments.map { it.toString() })).also {
        made = it
        it.begin()
      }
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

/** Where the calendar links are kept: Application Support/Calendars, beside sync's folder, which fileTextStorage keeps out of backups. */
private fun calendarLinksFile(): String = iosSyncFolder().substringBeforeLast('/') + "/Calendars/calendar-links.json"

/** Whether the iPhone's region writes the month first in a date, as the US does. */
private fun monthFirstRegion(): Boolean = DateOrders.startsWithMonth(NSDateFormatter.dateFormatFromTemplate("yMd", 0u, NSLocale.currentLocale).orEmpty())

/** A demo launch starts from nothing: the database file and SQLite's side files go. */
@OptIn(ExperimentalForeignApi::class)
private fun deleteDatabase(place: DatabasePlace) {
  val files = NSFileManager.defaultManager
  for (suffix in listOf("", "-wal", "-shm", "-journal")) {
    val path = place.folder + "/" + WaypointDatabase.FILE_NAME + suffix
    if (files.fileExistsAtPath(path)) files.removeItemAtPath(path, error = null)
  }
}
