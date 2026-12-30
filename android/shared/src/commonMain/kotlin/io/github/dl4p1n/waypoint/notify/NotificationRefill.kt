package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.plusSeconds
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.doses.DoseAnswer
import io.github.dl4p1n.waypoint.evening.EveningNotice
import io.github.dl4p1n.waypoint.evening.EveningNotifications
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.Summaries
import io.github.dl4p1n.waypoint.sessions.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** Whether the phone may show Waypoint's notifications. */
enum class NotificationAccess {
  /** Not asked yet. */
  NotAsked,
  Allowed,
  Denied,
}

/**
 * The phone's notification center, as [NotificationRefill] needs it: the iPhone's UNUserNotificationCenter in the app,
 * a fake in the tests. Ids are [PhoneNotification.id]s.
 */
interface PhoneNotificationCenter {
  suspend fun access(): NotificationAccess

  /** The ids still waiting for their time. */
  suspend fun pending(): List<String>

  /** The ids shown and still in the phone's list. */
  suspend fun delivered(): List<String>

  suspend fun setCategories(categories: List<PhoneCategory>)

  /** Sets [notification] for its time, replacing any with its id, or shows it straight away when [now]. Returns why it couldn't, or null. */
  suspend fun add(notification: PhoneNotification, now: Boolean = false): String?

  suspend fun remove(ids: List<String>)

  /** Takes these out of the phone's list, where they stay after going out. */
  suspend fun removeDelivered(ids: List<String>)
}

/** What one refill did, for the log and CI. */
data class RefillReport(
  val access: NotificationAccess,
  /** How many were planned: To do's, the evening's, the calendar's, Time to leave, and the note when the list was cut short. */
  val planned: Int,
  val todo: Int,
  val evening: Int,
  val calendar: Int = 0,
  val leave: Int = 0,
  val money: Int = 0,
  /** A Start session's check-in: one while its two minutes run, and none otherwise. */
  val session: Int = 0,
  val cut: Boolean,
  /** How many were handed to the phone, and how many it holds afterwards. */
  val set: Int,
  val pending: Int,
  /** Shown straight away: the evening's (EveningStore.checkDue) and the budget's (MoneyLook.due) due right now, and reminders missed while notifications were off. */
  val shownNow: Int,
  val problems: List<String> = emptyList(),
) {
  fun describe(): String =
    "access=$access planned=$planned todo=$todo evening=$evening calendar=$calendar leave=$leave money=$money session=$session cut=$cut set=$set pending=$pending shownNow=$shownNow" +
      if (problems.isEmpty()) "" else " problems=${problems.distinct().joinToString("; ")}"
}

/**
 * Keeps the phone's notifications set ahead: To do's reminders, the evening's (bedtime stages, their snooze, the
 * morning briefing and the Sunday summary) and calendar events' reminders ([CalendarPhoneReminders]) and Time to leave ([LeavePhoneReminders]), merged soonest first and held to the phone's 64 ([NotificationSchedule]).
 * Call [refill] when the app opens or comes back, after any change, and from the background refresh. Each refill:
 *
 * 1. Notes which evening notifications went out since last time (still in the phone's list, or set before and now
 *    past and gone), so nothing is sent twice ([EveningStore.delivered]).
 * 2. Shows what's due right now and wasn't set ahead ([EveningStore.checkDue]), as Android does when it wakes.
 * 3. Sets the whole list again, under the same lasting ids, and takes away what's no longer on it.
 * 4. Takes To do's reminders out of the phone's list once their item is done, deleted or moved to another time (here, on
 *    another device, or with Done on the card), and not because another device was done with the reminder; every return of one that kept reminding included, as Android cancels its card.
 *    A dose's card goes the same way once its day is answered ([PhoneReminders.doseCardsToClear]).
 * 5. Keeps one card per reminder that keeps reminding: when a later return is in the phone's list, the older ones go.
 *    The returns are separate requests set ahead, so the phone itself never replaces one with the next; this runs
 *    whenever the app opens or comes back, on the background refresh, when a notification is shown or answered.
 * 6. Does the same for the budget's own ([MoneyNotices]): what's due and unsaid is shown (after a sync too), what was
 *    answered on any device leaves the phone's list, and the rest take only places reminders leave free.
 * 7. Sets the check-in of a Start session's two minutes ([SessionNotifications]) while they run, also for one put
 *    aside by starting something else. Once the session is paused with Pause, ended or finished it's off the list, so
 *    the one waiting is taken away like anything else no longer planned, and one that already went out leaves the
 *    phone's list.
 *
 * Nothing is set until notifications are allowed, and what comes due while they're off isn't taken as sent: once they're
 * back, the reminders missed are shown as [MissedReminders] says. Bedtime stays gentle: notifications only, nothing is locked, and
 * every stage has Skip tonight. [answer] runs a notification's button.
 */
class NotificationRefill(
  private val center: PhoneNotificationCenter,
  private val reminders: PhoneReminders,
  private val evening: EveningStore,
  private val prefs: KeyValues,
  private val nights: Int = 3,
  private val calendar: CalendarPhoneReminders? = null,
  private val leave: LeavePhoneReminders? = null,
  private val money: MoneyNotices? = null,
  /**
   * The Start session that's going and any with a check-in still to say, read with nothing changed, or null for a phone
   * with no sessions.
   */
  private val sessions: (suspend () -> List<Session>)? = null,
) {
  private val lock = Mutex()
  private val off = NotificationsOff(prefs)

  /** The last refill's report. */
  var last: RefillReport? = null
    private set

  suspend fun refill(checkDue: Boolean = true): RefillReport =
    lock.withLock {
      val now = evening.now()
      // A dose whose day ended moves on first, so today's is there to be set. Nothing here may stop the rest.
      val caughtUp = runCatching { reminders.catchUp() }.exceptionOrNull()
      val access = center.access()
      // Set when they've just come back on: since when they were off.
      val offFrom = off.look(access == NotificationAccess.Allowed, now)
      val pending = center.pending()
      val delivered = center.delivered()
      val setBefore = remembered().toMap()
      // Set before, past their time and still waiting: going out right now, so left alone.
      val going = settleDelivered(delivered, pending, now, offSince = off.since ?: offFrom)
      // A heads-up whose Time to leave has come goes from the phone's list, as Android's is replaced.
      if (access == NotificationAccess.Allowed && leave != null) {
        LeavePhoneNotifications.headsUpsToClear(delivered, setBefore, now, leave.zone()).takeIf { it.isNotEmpty() }?.let { center.removeDelivered(it) }
      }

      val problems = ArrayList<String>()
      caughtUp?.let { problems += "doses didn't move on: $it" }
      var shownNow = 0
      // Looking marks the evening's as sent, so it's only done when they can be shown.
      val due = if (checkDue && access == NotificationAccess.Allowed) evening.checkDue().map { notice(it, now) } else emptyList()
      val immediate = due + (offFrom?.let { reminders.missed(it, now, delivered) } ?: emptyList())
      if (access == NotificationAccess.Allowed) {
        // The buttons first, so what's shown straight away has them too.
        center.setCategories(PhoneActions.categories(evening.bedtimeSettings()))
        for (n in immediate) {
          val problem = center.add(n, now = true)
          if (problem == null) shownNow++ else problems += problem
        }
      }

      // The budget's too, whatever asked for this refill: a sync may have brought one. A budget that can't be read stops nothing else.
      val moneyLook = money?.let { notices -> runCatching { notices.look() }.onFailure { problems += "the budget couldn't be read: $it" }.getOrNull() }
      val moneyShown = ArrayList<String>()
      if (access == NotificationAccess.Allowed && money != null && moneyLook != null) {
        moneyLook.answered(delivered).takeIf { it.isNotEmpty() }?.let { center.removeDelivered(it) }
        for (n in moneyLook.due) {
          if (n.id in delivered || going.any { it.first == n.id }) continue
          val problem = center.add(n, now = true)
          if (problem == null) {
            money.take(n.id)
            moneyShown += n.id
            shownNow++
          } else {
            problems += problem
          }
        }
      }

      // The sessions' check-ins. Sessions that can't be read stop nothing else, and have no check-in.
      val started = sessions?.let { read -> runCatching { read() }.onFailure { problems += "the session couldn't be read: $it" }.getOrNull() }.orEmpty()
      val checkIns = SessionNotifications.plan(started, now)
      if (access == NotificationAccess.Allowed && sessions != null) {
        SessionNotifications.toClear(delivered, started, now).takeIf { it.isNotEmpty() }?.let { center.removeDelivered(it) }
      }

      val (rows, items) = reminders.open()
      val todo = reminders.planned(now)
      if (access == NotificationAccess.Allowed) clearClosed(delivered, rows, items)
      val eveningList = evening.notifications(nights).map(EveningPhoneNotifications::of)
      val calendarList = calendar?.planned(now).orEmpty()
      val leaveList = leave?.planned(now).orEmpty()
      // While doses are set ahead, the note to open Waypoint is set a day before they'd run out, and moves on with them.
      val list = NotificationSchedule.merge(todo, eveningList, calendarList, leaveList, money = moneyLook?.ahead.orEmpty(), session = checkIns, now = now)
      // Waypoint is running, so one that was said has done its work.
      if (access == NotificationAccess.Allowed && NotificationSchedule.MORE_ID in delivered) center.removeDelivered(listOf(NotificationSchedule.MORE_ID))
      var set = 0
      if (access == NotificationAccess.Allowed) {
        val keep = list.map { it.id }.toSet() + immediate.map { it.id } + moneyShown + going.map { it.first }
        pending.filter { it !in keep }.takeIf { it.isNotEmpty() }?.let { center.remove(it) }
        val setNow = ArrayList<Pair<String, LocalDateTime>>()
        for (n in list) {
          // This refill has taken a moment. One already set that goes off about now is left as it is: set again just
          // past its time, it would never go off. One that wasn't set, and whose time came meanwhile, is shown.
          val at = evening.now()
          if (n.id in pending && setBefore[n.id] == n.at && !n.at.isAfter(at.plusSeconds(LEAVE_ALONE_SECONDS))) {
            set++
            setNow += n.id to n.at
            continue
          }
          val problem = center.add(n, now = n.id !in pending && !n.at.isAfter(at))
          if (problem == null) {
            set++
            setNow += n.id to n.at
          } else {
            problems += problem
          }
        }
        remember(going.filter { (id, _) -> setNow.none { it.first == id } } + setNow)
        rememberCards(rows, delivered + going.map { it.first })
      }
      val report =
        RefillReport(
          access = access,
          planned = list.size,
          todo = list.count { it.kind == PhoneKind.Todo },
          evening = list.count { it.kind == PhoneKind.Evening },
          calendar = list.count { it.kind == PhoneKind.Calendar },
          leave = list.count { it.kind == PhoneKind.Leave },
          money = list.count { it.kind == PhoneKind.Money },
          session = list.count { it.kind == PhoneKind.Session },
          cut = list.map { it.id }.toSet().let { set -> (todo + checkIns + eveningList + calendarList + leaveList).any { it.id !in set } },
          set = set,
          pending = if (access == NotificationAccess.Allowed) center.pending().size else pending.size,
          shownNow = shownNow,
          problems = problems,
        )
      last = report
      report
    }

  /**
   * Takes the reminders of items that are done or gone out of the phone's list straight away, as after a sync that
   * finished some on another device. A refill does it too.
   */
  suspend fun clearClosed() =
    lock.withLock {
      if (center.access() != NotificationAccess.Allowed) return@withLock
      val (rows, items) = reminders.open()
      clearClosed(center.delivered(), rows, items)
    }

  /**
   * The [delivered] To do notifications that were answered leave the phone's list: their item is done, gone or on
   * another date, or Not now is bringing it back. Of one that keeps reminding only the latest return stays
   * ([TodoNotifications.superseded]). A reminder that went off is dropped by another device, and any change to the
   * schedule there makes the rows again under new ids, so a card whose own row is gone is judged by its item.
   */
  private suspend fun clearClosed(delivered: List<String>, rows: List<ReminderEntity>, items: Map<Long, ItemEntity>) {
    val open = TodoNotifications.openReminders(rows, items)
    val cards = cards()
    val shown = delivered.mapNotNull(TodoNotifications::reminderOf).toSet()
    val closed =
      delivered.distinct().filter { id ->
        val reminder = TodoNotifications.reminderOf(id)
        if (reminder == null || reminder in open) return@filter false
        val card = cards[reminder] ?: return@filter true
        // A newer card of the same item is up, or the item was answered.
        shown.any { it > reminder && cards[it]?.item == card.item } ||
          rows.any { it.itemId == card.item && it.followUp } ||
          reminders.dueIfOpen(card.item) != card.due
      }
    val older = TodoNotifications.superseded(delivered.filter { it !in closed })
    val gone = closed + older + reminders.doseCardsToClear(delivered)
    if (gone.isNotEmpty()) center.removeDelivered(gone)
  }

  /**
   * A notification went out while the app was open, or was tapped: an evening one isn't sent again, and Time to leave
   * takes its heads-up out of the phone's list straight away.
   */
  suspend fun shown(id: String) =
    lock.withLock {
      settle(id, evening.now())
      // A return of a reminder that keeps reminding went out: the older cards of it leave the phone's list.
      if (TodoNotifications.reminderOf(id) != null && center.access() == NotificationAccess.Allowed) {
        val older = TodoNotifications.superseded(center.delivered() + id).filter { it != id }
        if (older.isNotEmpty()) center.removeDelivered(older)
      }
      // A dose's next card takes the one before it away.
      if (DoseNotifications.cardOf(id) != null && center.access() == NotificationAccess.Allowed) {
        val older = DoseNotifications.superseded(center.delivered() + id)
        if (older.isNotEmpty()) center.removeDelivered(older)
      }
      if (LeavePhoneNotifications.isLeaveNow(id)) center.removeDelivered(listOf(LeavePhoneNotifications.headsUpFor(id)))
    }

  /**
   * A notification's button ([PhoneActions]): Done or Not now on a reminder, Took it, Not now or Skip on a dose, Done: <step>, Not now or Skip tonight on a
   * bedtime stage. Then the list is set again. Returns what to say, as Android's reply, or null.
   */
  suspend fun answer(action: String, id: String, extras: Map<String, String>): String? {
    shown(id)
    val item = extras[PhoneActions.ITEM]?.toLongOrNull()
    val morning = extras[PhoneActions.MORNING]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val reply =
      when (action) {
        PhoneActions.TODO_DONE -> item?.let { reminders.done(it) }
        PhoneActions.TODO_NOT_NOW ->
          item?.let { reminders.notNow(it, extras[PhoneActions.REMINDER]?.toLongOrNull()) }?.also {
            // Not now answers the reminder: its cards go, and the one it moved comes back as a fresh one at its new time.
            val reminder = extras[PhoneActions.REMINDER]?.toLongOrNull() ?: TodoNotifications.reminderOf(id)
            val cards = center.delivered().filter { card -> TodoNotifications.reminderOf(card) == reminder }
            if (reminder != null && cards.isNotEmpty() && center.access() == NotificationAccess.Allowed) center.removeDelivered(cards)
          }
        PhoneActions.DOSE_TOOK -> answerDose(id, DoseAnswer.Took, extras)
        PhoneActions.DOSE_NOT_NOW -> answerDose(id, DoseAnswer.NotNow, extras)
        PhoneActions.DOSE_SKIP -> answerDose(id, DoseAnswer.Skip, extras)
        PhoneActions.BEDTIME_DONE -> extras[PhoneActions.STEP]?.let { evening.markStep(it, true, morning).text }
        PhoneActions.BEDTIME_NOT_NOW -> evening.snooze().text
        PhoneActions.BEDTIME_SKIP -> evening.skip(morning).text
        PhoneActions.WAIT_BOUGHT, PhoneActions.WAIT_LET_GO -> money?.answer(action, id)
        else -> null
      }
    refill(checkDue = false)
    return reply
  }

  /** A button on a dose's card, for the day it was for. The card is answered, so it leaves the phone's list. */
  private suspend fun answerDose(id: String, answer: DoseAnswer, extras: Map<String, String>): String? {
    val card = DoseNotifications.cardOf(id) ?: return null
    val reply = reminders.answerDose(card.itemId, card.day, answer, followUp = extras[PhoneActions.FOLLOW_UP] == "true")
    if (center.access() == NotificationAccess.Allowed) center.removeDelivered(listOf(id))
    return reply
  }

  /** What's due now, as the phone shows it straight away, under the id it would have had if set ahead. */
  private fun notice(notice: EveningNotice, now: LocalDateTime): PhoneNotification =
    when (notice) {
      is EveningNotice.Stage -> {
        val task = notice.task
        val category =
          when {
            notice.snoozes -> PhoneActions.BEDTIME_BED
            notice.step != null -> PhoneActions.bedtimeStep(task)
            notice.saveSpot -> PhoneActions.BEDTIME_SPOT
            else -> PhoneActions.BEDTIME
          }
        val extras = buildMap {
          put(PhoneActions.MORNING, notice.morning.toString())
          notice.step?.let { put(PhoneActions.STEP, it) }
          put(PhoneActions.PAGE, EveningPhoneNotifications.STAGE_PAGE)
        }
        PhoneNotification(EveningNotifications.stageId(notice.morning, task), now, notice.headline, notice.text, PhoneKind.Evening, category = category, extras = extras)
      }
      is EveningNotice.Summary -> {
        val id = if (notice.week) EveningNotifications.weekId(Summaries.weekOf(now.date)) else EveningNotifications.briefingId(now.date)
        PhoneNotification(id, now, notice.title, notice.text, PhoneKind.Evening, extras = mapOf(PhoneActions.PAGE to EveningPhoneNotifications.SUMMARY_PAGE))
      }
    }

  /**
   * The evening ones that went out: those still in the phone's list, and those set before whose time has passed and
   * that aren't waiting any more (shown, and maybe swiped away since). One whose time came after [offSince] was dropped
   * by the phone unseen, so it doesn't count. Returns those set before whose time has passed but that are still waiting,
   * as the phone is about to show them.
   */
  private suspend fun settleDelivered(delivered: List<String>, pending: List<String>, now: LocalDateTime, offSince: LocalDateTime?): List<Pair<String, LocalDateTime>> {
    for (id in delivered) settle(id, now)
    val waiting = pending.toSet()
    val going = ArrayList<Pair<String, LocalDateTime>>()
    for ((id, at) in remembered()) {
      if (at.isAfter(now)) continue
      if (id in waiting) going += id to at else if (offSince == null || !at.isAfter(offSince)) settle(id, now)
    }
    return going
  }

  /**
   * Marks one evening notification as gone out, only ever forward: the snooze once its time has come (a snooze set
   * again since keeps its own), and a summary only when it's newer than the last one sent. The budget's are marked as
   * said ([MoneyNotices.take]), so no other device says them again.
   */
  private suspend fun settle(id: String, now: LocalDateTime) {
    val local = evening.local
    when {
      id == EveningNotifications.SNOOZE_ID -> if (local.snoozedUntil?.isAfter(now) == false) evening.delivered(id)
      id.startsWith(BRIEFING) -> if (newer(id.removePrefix(BRIEFING), local.lastBriefing)) evening.delivered(id)
      id.startsWith(WEEK) -> if (newer(id.removePrefix(WEEK), local.lastWeek)) evening.delivered(id)
      id.startsWith(BEDTIME) -> evening.delivered(id)
      MoneyNotifications.isMoney(id) -> money?.take(id)
    }
  }

  private fun newer(day: String, last: LocalDate?): Boolean {
    val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return false
    return last == null || date > last
  }

  /** The notifications set last time, with their times, kept on the phone ([KeyValues]). */
  private fun remembered(): List<Pair<String, LocalDateTime>> =
    prefs.getString(SET_KEY).orEmpty().split('\n').mapNotNull { line ->
      val id = line.substringBefore('\t')
      val at = runCatching { StoredForms.readMoment(line.substringAfter('\t', "")) }.getOrNull()
      if (id.isEmpty() || at == null) null else id to at
    }

  private fun remember(set: List<Pair<String, LocalDateTime>>) {
    prefs.putString(SET_KEY, set.joinToString("\n") { (id, at) -> "$id\t${StoredForms.storeMoment(at)}" })
  }

  /** What a To do card was for: its item, and when that was due ([PhoneReminders.dueIfOpen]). */
  private data class Card(val item: Long, val due: String)

  /** What each reminder's cards are for, by the reminder's row id, kept while one may still be in the phone's list. */
  private fun cards(): Map<Long, Card> =
    prefs.getString(CARDS_KEY).orEmpty().split('\n').mapNotNull { line ->
      val parts = line.split('\t')
      val reminder = parts[0].toLongOrNull()
      val item = parts.getOrNull(1)?.toLongOrNull()
      if (reminder == null || item == null || parts.size < 3) null else reminder to Card(item, parts[2])
    }.toMap()

  private suspend fun rememberCards(rows: List<ReminderEntity>, shown: List<String>) {
    val up = shown.mapNotNull(TodoNotifications::reminderOf).toSet()
    val now = rows.mapNotNull { row -> reminders.dueIfOpen(row.itemId)?.let { row.id to Card(row.itemId, it) } }.toMap()
    // One that's up keeps what it was for when it went out.
    val kept = cards().filterKeys { it in up }
    prefs.putString(CARDS_KEY, (now + kept).entries.joinToString("\n") { (id, card) -> "$id\t${card.item}\t${card.due}" })
  }

  companion object {
    /** One already set and going off within this isn't set again. */
    private const val LEAVE_ALONE_SECONDS = 5L

    /** Where the items of To do's cards are kept between launches. */
    const val CARDS_KEY = "phone_todo_cards"

    /** Where the notifications set ahead are kept between launches, with their times. */
    const val SET_KEY = "phone_notifications_set"

    private const val BRIEFING = "briefing:"
    private const val WEEK = "week:"
    private const val BEDTIME = "bedtime:"

    /** The tables whose changes can change the list: To do's items, reminders and doses taken, the evening's with the spots and sessions its stages speak of, the schedule, and the budget's, whose figures the summaries say. */
    val TABLES =
      arrayOf(
        "items",
        "reminders",
        "dose_taken",
        "work_hours",
        "work_dates",
        "bedtime_marks",
        "handoffs",
        "activation_sessions",
        "preferences",
        "calendars",
        "calendar_occurrences",
        "calendar_type_rules",
        "regular_schedule",
        "wait_list",
        "expenses",
        "budget_categories",
        "budget_accounts",
        "budget_schedule",
        "checking_activity",
        "card_payments",
        "import_matches",
        "other_income",
        "pay_calendar",
        "pay_deposits",
        "repayments",
        "repayment_shares",
      )

    /** Each change to [TABLES], for a phone to set the list again (debounced by the caller). */
    fun changes(db: WaypointDatabase): Flow<Set<String>> = db.invalidationTracker.createFlow(*TABLES, emitInitialState = false)
  }
}
