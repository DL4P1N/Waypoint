package io.github.dl4p1n.waypoint

import io.github.dl4p1n.waypoint.alarms.ReminderRound
import io.github.dl4p1n.waypoint.alarms.SessionCheckIn
import io.github.dl4p1n.waypoint.alarms.ReminderWork
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.notify.NotificationsOff
import kotlin.time.toKotlinInstant
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.alarms.ReminderAlarms
import io.github.dl4p1n.waypoint.alarms.FileHandOffStore
import io.github.dl4p1n.waypoint.alarms.HandOffLink
import io.github.dl4p1n.waypoint.alarms.HandOffNotices
import io.github.dl4p1n.waypoint.alarms.ReminderHandOff
import io.github.dl4p1n.waypoint.alarms.ReminderNotifier
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.open
import io.github.dl4p1n.waypoint.data.toItem
import io.github.dl4p1n.waypoint.sessions.SessionStore
import io.github.dl4p1n.waypoint.sync.engine.RingReminder
import io.github.dl4p1n.waypoint.sync.engine.SyncMessages
import io.github.dl4p1n.waypoint.backup.BackupWords
import io.github.dl4p1n.waypoint.backup.Backups
import io.github.dl4p1n.waypoint.backup.DamagedData
import io.github.dl4p1n.waypoint.backup.WaitingRestore
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.budget.BankProfilesSource
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.data.cards.CardRepository
import io.github.dl4p1n.waypoint.alarms.EveningNotifier
import io.github.dl4p1n.waypoint.alarms.MoneyNotifier
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.notify.MoneyNotices
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.evening.EveningPrefs
import io.github.dl4p1n.waypoint.data.evening.ScheduleEveningCalendar
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.StoreSyncedPrefs
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.extras.FeedbackRepository
import io.github.dl4p1n.waypoint.data.session.SessionRepository
import io.github.dl4p1n.waypoint.data.suggest.SuggestionMemory
import io.github.dl4p1n.waypoint.data.suggest.SuggestionStore
import io.github.dl4p1n.waypoint.ui.settings.LookStore
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import io.github.dl4p1n.waypoint.ui.todo.ListPrefs
import io.github.dl4p1n.waypoint.ui.todo.CalendarHooks
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import io.github.dl4p1n.waypoint.core.calendar.CalendarFollow
import io.github.dl4p1n.waypoint.widget.WidgetUpdates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.github.dl4p1n.waypoint.data.sync.PrivateSyncRows
import io.github.dl4p1n.waypoint.data.sync.loadSyncSchema
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import android.provider.Settings as SystemSettings
import androidx.room.InvalidationTracker
import io.github.dl4p1n.waypoint.sync.KeystoreBox
import io.github.dl4p1n.waypoint.sync.NsdFinder
import io.github.dl4p1n.waypoint.sync.engine.PairFlow
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.SyncData
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.sync.engine.SyncOnChange
import io.github.dl4p1n.waypoint.sync.SyncWork
import io.github.dl4p1n.waypoint.sync.TlsConnector
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarReminders
import io.github.dl4p1n.waypoint.core.calendar.LeaveAlerts
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.data.calendar.CalendarLinkStore
import io.github.dl4p1n.waypoint.data.calendar.CalendarWork
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.data.calendar.UrlConnectionHttp
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlinx.datetime.toKotlinLocalDateTime

/** Holds the one database and repository the app, its alarms and its notifications share. */
class WaypointApp : Application() {
  val database: WaypointDatabase by lazy {
    // A restore made over damaged data waits for a start, since the file can't change while the app has it open.
    restoredAtStart = WaitingRestore.putInPlace(this)
    WaypointDatabase.open(this, onEmptied = ::sayDataWasDamaged)
  }

  /**
   * Says, on the bar of the next page shown, that the data here was damaged and the app began again empty
   * ([DamagedData]). The note of it stays until a page has taken the message, so it's said again at the next start
   * if the app was closed first, and then never again.
   */
  private fun sayDataWasDamaged() {
    val place = noBackupFilesDir
    if (!DamagedData.toTell(place)) return
    val words = if (syncIdentity.pairedDevice != null) BackupWords.WAS_DAMAGED_PAIRED else BackupWords.WAS_DAMAGED
    messages.say(UiMessage(words).whenTaken { DamagedData.told(place) })
  }

  /** Whether a waiting restore went in when the database was opened, so what follows a restore still has to run. */
  @Volatile private var restoredAtStart = false

  val alarms: ReminderAlarms by lazy {
    // A card taken down because its item was answered here, from To do, the widget or anywhere else, is one the PC
    // needn't be asked about again.
    ReminderAlarms(this, nextReminder = { nextWake() }, onCleared = { ids ->
      scope.launch {
        cards.closed(ids)
        handOff.forget(ids)
      }
    })
  }

  val repository: TodoRepository by lazy { TodoRepository(database, TodoRepository.systemNow, alarms) }

  /** Start sessions and saved spots. Start them from anywhere with ui.session.Sessions. */
  val sessions: SessionRepository by lazy { SessionRepository(database, TodoRepository.systemNow, repository, alarms).also { it.suggestion = suggestion } }

  /**
   * What's typed in Save my spot while it's open. Sharing to Waypoint, the Quick Settings tile and most notifications
   * bring To do forward and close whatever is over it, so the form fills itself in from here when it's opened again.
   * Save, Cancel and Back let go of it.
   */
  var spotDraft: SpotForm? = null

  /** What the suggestion on To do remembers and learns from: reminder answers, Not now, and passes for today. */
  val suggestion: SuggestionStore by lazy { SuggestionStore(database.suggestion(), SuggestionMemory.Prefs(getSharedPreferences("settings", MODE_PRIVATE))) }

  /** Doses: Mark as a dose, Took it, and "did I take my meds?". */
  val doses: DoseRepository by lazy { DoseRepository(database, TodoRepository.systemNow, alarms, KeyValues(this, Settings.THIS_INSTALL)) }

  /** Waiting on someone, with its one follow-up nudge. */
  val waiting: WaitingStore by lazy { WaitingStore(database, { TodoRepository.systemNow.now().toKotlinLocalDateTime() }) { alarms.rearm() } }

  /** This didn't help, kept for Settings, Feedback. */
  val feedback: FeedbackRepository by lazy { FeedbackRepository(database, TodoRepository.systemNow) }

  /** What reminder cards' buttons do. */
  val cards: CardRepository by lazy {
    CardRepository(database, TodoRepository.systemNow, repository, sessions, alarms, answered = { id -> handOff.forget(listOf(id)) }, doses = doses, waits = waiting).also {
      it.suggestion = suggestion
    }
  }

  /** The Budget page's data and changes. To do's money line and Find anywhere read it too. */
  val budget: BudgetStore by lazy { BudgetStore(database, { TodoRepository.systemNow.now().toKotlinLocalDateTime() }, profiles = bankProfiles.profiles, monthFirstRegion = { android.text.format.DateFormat.getDateFormatOrder(this).first() == 'M' }) }

  /** The Lists page's data: Shopping and the user's own lists. Other pages can read observeSummaries() from it. */
  val lists: ListsRepository by lazy { ListsRepository(database, repository, TodoRepository.systemNow) }

  val notifier: ReminderNotifier by lazy { ReminderNotifier(this, soundOn = { look.cardSound.value }) }

  /** The "two minutes are up" check-in, which waits while notifications are off instead of being lost. */
  val checkIn: SessionCheckIn by lazy {
    SessionCheckIn(
      notifier::canCheckIn,
      sessions::takeDuePrompt,
      notifier::sessionPrompt,
      showing = notifier::sessionPromptsShowing,
      over = SessionStore(database, { TodoRepository.systemNow.now().toKotlinLocalDateTime() }, finish = {})::over,
      takeDown = notifier::cancelSessionPrompt,
    )
  }

  val settings: Settings by lazy { Settings(getSharedPreferences("settings", MODE_PRIVATE), getSharedPreferences(Settings.THIS_INSTALL, MODE_PRIVATE)) }

  /**
   * The background and accent, which the whole app follows as soon as they change: picked here, or arriving from the
   * PC or the iPhone through the synced preferences.
   */
  val look: LookStore by lazy { LookStore(KeyValues(this, "settings"), StoreSyncedPrefs { evening }, scope) }

  /** Back up now, Restore, and the daily copies kept on the phone. */
  val backups: Backups by lazy {
    Backups(this, database, TodoRepository.systemNow, afterRestore = { syncIdentity.resetCursors(); alarms.rearm() }, syncSchema = { syncSchema }, syncDevice = { syncIdentity.pairedDevice })
  }

  /** sync/schema.json, the contract shared with the PC. */
  val syncSchema: SyncSchema by lazy { loadSyncSchema(this) }

  /**
   * This phone's sync identity, in the no-backup folder, with its device key sealed by a Keystore key. Unpaired until
   * the phone pairs with a PC.
   */
  val syncIdentity: SyncIdentityFile by lazy { SyncIdentityFile(fileTextStorage(File(noBackupFilesDir, "sync-identity.json").path), KeystoreBox()) }

  /** Synced values kept out of the database and out of backups: the PC's bank profiles. */
  val syncPrivate: PrivateSyncRows by lazy { PrivateSyncRows.open(this) }

  /** The PC's bank profiles, which Budget reads. */
  val bankProfiles: BankProfilesSource by lazy { BankProfilesSource(syncPrivate) }

  /**
   * The phone's side of PC sync. After a merge, alarms follow the merged reminders, and the notices go for finished
   * items and for doses whose day was answered on another device.
   */
  val syncStore: RoomSyncStore by lazy {
    RoomSyncStore(database, syncSchema, syncIdentity, log = { android.util.Log.w("WaypointSync", it) }, privateRows = syncPrivate) { summary ->
      // Corrections and calendar options from the PC apply straight away, and their calendars are read again.
      runCatching { schedule.afterSync(summary.written) }
      // A dose day the PC marked taken, which this phone had moved the dose onto, isn't asked about again.
      runCatching { doses.catchUp() }
      runCatching { dropSettledDoseCards() }
      // What the budget brought is said now, before Android can put the app away. The PC isn't asked in the middle of its own sync.
      runCatching { moneyNotices.check(moneyNotifier) }
      alarms.rearm()
      notifier.cancel(summary.itemsClosed)
    }
  }

  /**
   * PC sync: pairing, sessions and Stop syncing. While unpaired it makes no socket and never asks for the network
   * service discovery manager.
   */
  val sync: SyncEngine by lazy {
    val data =
      object : SyncData {
        override val store get() = syncStore

        override suspend fun turnOn(now: kotlin.time.Instant) = syncStore.turnOn(now)

        override suspend fun clockDevice(): String? = syncStore.clockDevice()

        override suspend fun localChangeSeq(): Long = syncStore.localChangeSeq()

        override suspend fun fixClockAhead(now: kotlin.time.Instant): Boolean = syncStore.fixClockAhead(now)
      }
    SyncEngine(
      identity = syncIdentity,
      data = data,
      connector = TlsConnector(),
      finder = { NsdFinder(this) },
      reach = { NsdFinder.reach(this) },
      now = { kotlin.time.Clock.System.now() },
      phoneName = { SystemSettings.Global.getString(contentResolver, SystemSettings.Global.DEVICE_NAME) ?: android.os.Build.MODEL },
      app = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1.0",
      onPaired = { SyncWork.schedule(this) },
      onStopped = { SyncWork.cancel(this) },
      // Records skipped because they can't be read, by table and uid only: never a value, key or code.
      log = { android.util.Log.w("WaypointSync", it) },
    )
  }

  /**
   * The reminder hand-off (docs/design/sync-design.md 3): a paired phone asks the PC before ringing. An unpaired phone never
   * asks and rings exactly as it always has.
   */
  val handOff: ReminderHandOff by lazy {
    val link =
      object : HandOffLink {
        override suspend fun paired() = sync.pairState() == PairState.PAIRED

        override suspend fun record(itemId: Long) = syncStore.itemRecord(itemId)

        override suspend fun ring(reminders: List<SyncMessages.Ringing>) = sync.ring(reminders)

        override suspend fun check(pc: String, reminders: List<RingReminder>) = sync.check(pc, reminders)
      }
    val notices =
      object : HandOffNotices {
        // Dose and waiting-on cards take the same path: the PC shows them while it's in use, and otherwise they ring here.
        override suspend fun ring(fired: List<FiredReminder>, now: LocalDateTime) {
          // One the PC took just before notifications went off may only come back here long after.
          val (cards, note) = reminderRound.split(fired, now)
          notifier.missed(note)
          notifier.show(cards, now, waitingAmong(cards))
        }

        override suspend fun quiet(fired: List<FiredReminder>, now: LocalDateTime) = notifier.showOnPc(fired, now, waitingAmong(fired))

        override suspend fun clear(itemIds: Collection<Long>) {
          notifier.cancel(itemIds)
          cards.closed(itemIds)
        }
      }
    ReminderHandOff(
      link,
      notices,
      FileHandOffStore(File(noBackupFilesDir, "reminder-handoff.json")),
      openItem = { id -> database.items().find(id)?.toItem()?.takeIf { !it.done && !it.canceled } },
      settled = { id, day -> doses.cardSettled(id, day) },
    )
  }

  /**
   * A dose's card goes once the day it's for is answered: taken or skipped on the PC and synced, or taken here from
   * To do. Only for that day, so tomorrow's card, one Not now is bringing back, and one whose day only went past at
   * midnight all stay. The checks on the PC's copy stop with it.
   */
  private suspend fun dropSettledDoseCards() {
    handOff.dropSettled(notifier.doseCards())
  }

  /**
   * Work hours, bedtime, the morning briefing and the Sunday summary: the shared EveningStore on the app's database.
   * Bedtime reads the regular schedule and calendars from [schedule]; what this phone sent stays in its "evening"
   * SharedPreferences, as before.
   */
  val evening: EveningStore by lazy {
    EveningStore(
      database,
      clock = { TodoRepository.systemNow.now().toKotlinLocalDateTime() },
      local = EveningPrefs.local(getSharedPreferences(EveningPrefs.FILE, MODE_PRIVATE)),
      calendar = ScheduleEveningCalendar(schedule),
      lastSpotSaved = { sessions.lastSpotSaved()?.toKotlinLocalDateTime() },
      working = { sessions.activeTaskTitle() },
      budget = { budget.current() },
    )
  }

  val eveningNotifier: EveningNotifier by lazy { EveningNotifier(this) }

  /** Posts the evening's due notices. A paired phone asks the PC before a bedtime stage buzzes: while it's in use, it shows its own. */
  suspend fun checkEvening() {
    // Looking marks them as sent, so while notifications are off nothing looks.
    if (!notifier.allowed()) return
    evening.checkDue(eveningNotifier) { sync.pairState() == PairState.PAIRED && sync.pcInUse() }
  }

  /** The budget's notifications: a waiting purchase whose wait is over, payment app money to ask about, and a pay calendar about to run out. */
  val moneyNotices: MoneyNotices by lazy { MoneyNotices(budget, evening, KeyValues(this, "money_notices")) }

  /** [notifier] makes the channels it shares: Replies, and the quiet one for what's on the PC. */
  val moneyNotifier: MoneyNotifier by lazy { notifier.let { MoneyNotifier(this) } }

  /** Shows what the budget has to say and takes down what was answered. A wait goes quietly while a paired PC in use says it too. */
  suspend fun checkMoney() = moneyNotices.check(moneyNotifier) { sync.pairState() == PairState.PAIRED && sync.pcInUse() }

  /** The section of Budget a tapped notification asked for, until the navigation takes it, then until Budget shows it. */
  val openBudget = MutableStateFlow<BudgetSection?>(null)
  val budgetSection = MutableStateFlow<BudgetSection?>(null)

  /** A purchase set to wait, or one or a payment answered in the app or on another device, sets the alarm again and takes its notification away. */
  private fun checkMoneyWhenItChanges() {
    val changes = Channel<Unit>(Channel.CONFLATED)
    database.invalidationTracker.addObserver(
      object : InvalidationTracker.Observer(arrayOf("wait_list", "repayments", "budget_schedule", "pay_calendar")) {
        override fun onInvalidated(tables: Set<String>) {
          changes.trySend(Unit)
        }
      }
    )
    scope.launch {
      for (ignored in changes) {
        // Many changes in a row are looked at once.
        delay(MONEY_SETTLE_MS)
        runCatching { checkMoney() }
        runCatching { alarms.rearm() }
      }
    }
  }

  /** A session ended, finished or its task checked off, here or on another device, takes its check-in away. */
  private fun clearCheckInsWhenSessionsChange() {
    database.invalidationTracker.addObserver(
      object : InvalidationTracker.Observer(arrayOf("activation_sessions", "items")) {
        override fun onInvalidated(tables: Set<String>) {
          scope.launch { runCatching { checkIn.clearOver() } }
        }
      }
    )
  }

  /** A waypoint://pair link the phone's camera app opened, waiting for the pairing screen to take it. */
  val pairLink = MutableStateFlow<String?>(null)

  /** The pairing screens' steps. Pairing runs in [scope], so it finishes even if the screen is left. */
  val pairFlow: PairFlow by lazy { PairFlow(sync::pair, sync::pairTyped, scope) { System.currentTimeMillis() / 1000 } }

  /**
   * Takes a waypoint://pair link only within 10 minutes of the user opening Pair with your PC, so another app can't
   * start a pairing (docs/design/sync-design.md 2.3). Returns whether it was taken.
   */
  fun takePairLink(link: String, nowMs: Long): Boolean {
    val opened = syncIdentity.pairingOpenedAt ?: return false
    if (nowMs - opened !in 0..10 * 60_000L) return false
    pairLink.value = link
    return true
  }

  /** A change here syncs soon; one seen in a sync's quiet is checked again after it (shared with the iPhone). */
  private val syncOnChange: SyncOnChange by lazy { SyncOnChange(scope, sync, syncSoon = { SyncWork.soon(this) }) }

  /**
   * Once paired, a change to the user's data syncs 5 seconds later (the triggers write sync_rows for every change).
   * Changes a sync itself merged in don't start another one; a change made during a sync or just after it is sent
   * once that sync's quiet is over ([SyncOnChange]).
   */
  fun watchForChanges() {
    database.invalidationTracker.addObserver(
      object : InvalidationTracker.Observer(arrayOf("sync_rows")) {
        override fun onInvalidated(tables: Set<String>) {
          if (sync.status.value.state == PairState.PAIRED) syncOnChange.changed()
        }
      }
    )
  }

  /**
   * Typed items and calendar events that are the same show as one row (plan 2.5), so whenever the items change they're
   * matched again, and Done on a typed item marks its calendar event too.
   */
  private fun matchWhenItemsChange() {
    database.invalidationTracker.addObserver(
      object : InvalidationTracker.Observer(arrayOf("items")) {
        override fun onInvalidated(tables: Set<String>) {
          scope.launch { runCatching { schedule.matchTypedItems() } }
        }
      }
    )
  }

  /**
   * A typed item that moved with its calendar event says so on To do's bar (plan 2.5): "Moved Paper 2 to Friday, as
   * Made-up school says." Undo puts it back and it keeps that date.
   */
  private fun sayFollows() {
    scope.launch {
      schedule.follows.collect { follows ->
        messages.say(UiMessage(CalendarFollow.message(follows, LocalDate.now())) { schedule.keepDates(follows) })
      }
    }
  }

  override fun onCreate() {
    super.onCreate()
    // Budget reads the bank profiles the PC sent, and the new ones each sync brings.
    bankProfiles.follow(scope)
    // Only a paired phone schedules anything; an unpaired one just reads its own file.
    scope.launch {
      // What follows a restore that went in at this start: sync's cursors start over before sync is scheduled, and
      // the alarms are set from the restored reminders. Nothing here may stop the rest of the start.
      runCatching { backups.finishRestore(restoredAtStart) }
      runCatching { sayDataWasDamaged() }
      if (sync.refresh().state == PairState.PAIRED) SyncWork.schedule(this@WaypointApp)
      watchForChanges()
    }
    // The home-screen widget redraws whenever the items change, wherever the change came from.
    WidgetUpdates.watch(this)
    matchWhenItemsChange()
    checkMoneyWhenItChanges()
    clearCheckInsWhenSessionsChange()
    sayFollows()
    // Calendar links are read only once the user turned reading on and added one.
    if (calendarLinks.readLinks) {
      CalendarWork.schedule(this)
      CalendarWork.soon(this)
    }
  }

  /** Calendar links themselves, kept apart from the database and out of backups. */
  val calendarLinks: CalendarLinkStore by lazy { CalendarLinkStore.open(this) }

  /** The regular schedule, calendar links and the commitments they make. */
  val schedule: ScheduleRepository by lazy {
    ScheduleRepository(
      database,
      calendarLinks,
      CalendarFetcher(UrlConnectionHttp()),
      rules = { SharedCalendarFiles.rules(assets) },
      zones = { SharedCalendarFiles.windowsZones(assets) },
      background = scope,
      itemDone = { id, done -> if (done) repository.finish(id) else repository.reopen(id) },
      itemMoved = { id, date -> repository.reschedule(id, date) },
    ).also { it.afterChange = { alarms.rearm() } }
  }

  /** Calendar reminders already shown, so each shows once. */
  private val calendarSent: SharedPreferences by lazy { getSharedPreferences("calendar_reminders", MODE_PRIVATE) }

  /** Shows any calendar reminder by type that's due (plan 2.7), once each. */
  private suspend fun calendarReminders() {
    val now = Instant.now()
    val stored = calendarSent.getStringSet(SENT, emptySet()).orEmpty()
    val sent = CalendarReminders.upgraded(stored, now)
    val due = CalendarReminders.due(schedule.remindersNow(), now, sent)
    due.forEach { notifier.calendarReminder(it) }
    if (due.isNotEmpty() || sent != stored) {
      // Keys name a start time, so only the last two days' are worth keeping.
      val cutoff = now.minus(Duration.ofDays(2)).toString()
      val kept = CalendarReminders.withShown(sent, due, now).filter { it.substringAfter('@').substringBefore('/') >= cutoff }.toSet()
      calendarSent.edit().putStringSet(SENT, kept).apply()
    }
  }

  private suspend fun nextCalendarReminder(): LocalDateTime? {
    val sent = calendarSent.getStringSet(SENT, emptySet()).orEmpty()
    return CalendarReminders.nextAt(schedule.remindersNow(), Instant.now(), sent)?.let { LocalDateTime.ofInstant(it, ZoneId.systemDefault()) }
  }

  /** What To do and Week do with calendar events: What is this?, Hide this series, Remind me before and Not the same. */
  fun calendarHooks(): CalendarHooks =
    CalendarHooks(
      matchedItems = schedule.observeMatchedItems(),
      correct = { id, type -> schedule.correct(id, type) },
      notTheSame = { id, title -> schedule.notTheSame(id, title) },
      remindBefore = { id, minutes -> schedule.remindBefore(id, minutes) },
      seriesRemindBefore = { id -> schedule.seriesRemindBefore(id) },
      standIns = schedule.observeStandIns(),
      quietWeek = { today -> schedule.observeQuietWeek(today) },
    )

  /** Time to leave alerts already shown, so each shows once. */
  private val leaveSent: SharedPreferences by lazy { getSharedPreferences("leave_alerts", MODE_PRIVATE) }

  /** Turns background reading of calendar links on or off with the Read calendar links switch. */
  fun calendarReading(on: Boolean) {
    calendarLinks.readLinks = on
    if (on) {
      CalendarWork.schedule(this)
      CalendarWork.soon(this)
    } else CalendarWork.cancel(this)
  }

  /** Shows any Time to leave alert that's due, once each. */
  private suspend fun leaveAlerts() {
    val now = Instant.now()
    val commitments = schedule.commitmentsNow()
    val sent = leaveSent.getStringSet(SENT, emptySet()).orEmpty()
    val due = LeaveAlerts.due(LeaveAlerts.upcoming(commitments, LocalDate.now()), now, sent, busy = commitments.isBusy(now.toKotlinInstant()))
    due.forEach { notifier.leaveAlert(it.key, it.title, it.text) }
    if (due.isNotEmpty()) {
      // Keys name a start time, so only the last day's are worth keeping.
      val cutoff = now.minus(Duration.ofDays(2)).toString()
      val kept = (sent + due.map { it.key }).filter { it.substringAfter('@').substringBefore('/') >= cutoff }.toSet()
      leaveSent.edit().putStringSet(SENT, kept).apply()
    }
  }

  private suspend fun nextLeaveAlert(): LocalDateTime? {
    val now = Instant.now()
    val commitments = schedule.commitmentsNow()
    val sent = leaveSent.getStringSet(SENT, emptySet()).orEmpty()
    return LeaveAlerts.nextAt(LeaveAlerts.upcoming(commitments, LocalDate.now()), now, sent)?.let { LocalDateTime.ofInstant(it, ZoneId.systemDefault()) }
  }

  /** The messages every screen shows on To do's bar. */
  val messages = MessageBus()

  /** Work that outlives a screen or a broadcast, such as sending reminders. */
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /** The due reminders, and the ones held while notifications are off. */
  private val reminderRound: ReminderRound by lazy {
    val work =
      object : ReminderWork {
        // With them, a dose's day that another device's midnight ended while it isn't over here.
        override suspend fun takeDue() = repository.fireDue() + runCatching { doses.takeDueAsks() }.getOrDefault(emptyList())

        override suspend fun moveOnMissed() = repository.moveOnMissed()

        override suspend fun shown(fired: FiredReminder) = cards.shown(fired)

        override suspend fun deliver(fired: List<FiredReminder>, now: LocalDateTime) = handOff.deliver(fired, now)

        override suspend fun checkHandedOver(now: LocalDateTime) = handOff.checkDue(now)

        override suspend fun note(missed: List<FiredReminder>) = notifier.missed(missed)
      }
    ReminderRound(notifier::canRemind, NotificationsOff(KeyValues(this, Settings.THIS_INSTALL)), repository::now, work)
  }

  /**
   * Sends any reminders that are due, missed ones included (asking a paired PC first), checks on the ones the PC is
   * showing, holds cards with Start that were left up for half an hour, and says when a two-minute try is up. Then
   * the alarm is set for whichever comes next. While notifications are off, reminders and alerts are left as they are.
   */
  suspend fun catchUp() {
    // A dose whose day ended unanswered moves on first, so today's reminder is there to go out. Nothing here may
    // stop the reminders below from going out.
    runCatching { doses.catchUp() }
    runCatching { dropSettledDoseCards() }
    val canRemind = reminderRound.run()
    cards.holdUnanswered()
    checkIn.run()
    runCatching { checkIn.clearOver() }
    if (canRemind) {
      runCatching { leaveAlerts() }
      runCatching { calendarReminders() }
    }
    runCatching { checkEvening() }
    runCatching { checkMoney() }
    alarms.rearm()
    backups.backUpIfDue()
  }

  /** The earliest of the next reminder, the next card to look at again, and the next session check-in. */
  private suspend fun nextWake(): LocalDateTime? {
    val canRemind = notifier.canRemind()
    val now = repository.now()
    val times =
      listOf(if (canRemind) repository.nextReminderAt() else repository.nextReminderAfter(now), cards.nextCheckAt(), checkIn.nextAt(sessions.nextPromptAt(), now), handOff.nextCheckAt(), doses.nextMoveOnAt(), doses.nextAskAt(), repository.nextMissedAt(), runCatching { evening.nextAt()?.toJavaLocalDateTime() }.getOrNull(), runCatching { moneyNotices.nextAt()?.toJavaLocalDateTime() }.getOrNull(), runCatching { nextLeaveAlert() }.getOrNull(), runCatching { nextCalendarReminder() }.getOrNull())
    return ReminderRound.nextWake(times, canRemind, now)
  }

  /** Which of these reminders' items wait on someone, so their cards offer Follow up and Still waiting. */
  private suspend fun waitingAmong(fired: List<FiredReminder>): Set<Long> =
    runCatching { waiting.waitingAmong(fired.map { it.item.id }) }.getOrDefault(emptySet())

  companion object {
    private const val SENT = "sent"
    private const val MONEY_SETTLE_MS = 500L

    fun of(context: Context): WaypointApp = context.applicationContext as WaypointApp
  }
}

/**
 * The few choices the app remembers. Nothing here is tracked or sent anywhere. [install] holds the answers about what
 * Android allows this install to do. Android forgets those when the app is reinstalled or moved to a new phone, so the
 * file is left out of backups and transfers (data_extraction_rules.xml, backup_rules.xml), and the app asks again.
 */
class Settings(private val prefs: SharedPreferences, private val install: SharedPreferences) : ListPrefs {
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
    get() = install.getBoolean("notifications_answered", false)
    set(value) = install.edit().putBoolean("notifications_answered", value).apply()

  /** Set once the note asking to allow exact alarms has been answered or skipped. */
  var exactAlarmsAnswered: Boolean
    get() = install.getBoolean("exact_alarms_answered", false)
    set(value) = install.edit().putBoolean("exact_alarms_answered", value).apply()

  /** Set when Nearby devices was refused, so the next ask sends them to the app's settings instead. */
  var nearbyDenied: Boolean
    get() = install.getBoolean("nearby_denied", false)
    set(value) = install.edit().putBoolean("nearby_denied", value).apply()

  /** Set once the note saying reminders may come a little late has been shown. */
  var inexactNoted: Boolean
    get() = install.getBoolean("inexact_noted", false)
    set(value) = install.edit().putBoolean("inexact_noted", value).apply()

  companion object {
    /** The [install] file's name. */
    const val THIS_INSTALL = "this_install"
  }
}
