package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.budget.BankProfiles
import io.github.dl4p1n.waypoint.budget.BudgetBook
import io.github.dl4p1n.waypoint.budget.BudgetData
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.budget.PaymentAppAnswers
import io.github.dl4p1n.waypoint.budget.PaymentAppRepayment
import io.github.dl4p1n.waypoint.budget.RepaymentRow
import io.github.dl4p1n.waypoint.budget.WaitRow
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.evening.BedtimeSchedule
import io.github.dl4p1n.waypoint.evening.EveningStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil

/**
 * The budget's notifications, with the PC's words (WaypointWorker.Checks.cs and WaypointWorker.Email.cs): a waiting
 * purchase whose wait is over, payment app money that came in, asking what it was, and a pay calendar about to run out.
 * Each id names what it asks about for good, so setting it again replaces it. A tap opens Budget at [PhoneActions.SECTION].
 */
object MoneyNotifications {
  const val PAGE = "Budget"
  const val THREAD = "budget"

  private const val WAIT = "wait:"
  private const val PAYMENT = "payment:"
  private const val PAY_CALENDAR = "paycalendar:"

  fun waitId(uid: String) = "$WAIT$uid"

  /** The waiting purchase an id names, by its uid, or null for another kind of notification. */
  fun waitOf(id: String): String? = if (id.startsWith(WAIT)) id.removePrefix(WAIT) else null

  /** A payment's id, from its lasting key. Ids are kept in lines, so it has no tab or line break. */
  fun paymentId(importKey: String) = PAYMENT + importKey.replace(BREAKS, " ")

  fun isPayment(id: String) = id.startsWith(PAYMENT)

  /** Whether an id is one of the budget's. */
  fun isMoney(id: String) = waitOf(id) != null || isPayment(id) || payCalendarOf(id) != null

  fun payCalendarId(last: LocalDate) = "$PAY_CALENDAR$last"

  /** The last pay date an id is about, as it's stored, or null for another kind. */
  fun payCalendarOf(id: String): String? = if (id.startsWith(PAY_CALENDAR)) id.removePrefix(PAY_CALENDAR) else null

  /** The pay dates read from a file run out on [last]. New ones are read on the PC, so it says where. */
  fun payCalendar(last: LocalDate, at: LocalDateTime) =
    PhoneNotification(
      id = payCalendarId(last),
      at = at,
      title = "Pay calendar",
      body =
        "Your pay calendar runs through ${BudgetText.short(last)} ${last.year}. Drop next year's into the Ask window on your PC when you have it. " +
          "Until then, forecasts go back to your usual pattern.",
      kind = PhoneKind.Money,
      extras = extras(BudgetSection.Payday),
      thread = THREAD,
    )

  /** "Wait's over: Desk lamp", why it was wanted, its price, and Bought it and Let it go. */
  fun wait(row: WaitRow, at: LocalDateTime): PhoneNotification {
    val why = row.reason?.let { "You wanted it: $it\n" } ?: ""
    return PhoneNotification(
      id = waitId(row.uid),
      at = at,
      title = "Wait's over: ${row.description}",
      body = "${why}Price: ${BudgetText.money(row.priceCents)}\nStill want it?",
      kind = PhoneKind.Money,
      category = PhoneActions.WAIT,
      extras = extras(BudgetSection.Waiting),
      thread = THREAD,
    )
  }

  /**
   * Payment app money that came in, with the question Budget asks. It has no buttons: paid back needs its purchases
   * picked, so a tap opens the question at the top of Budget.
   */
  fun payment(money: PaymentAppRepayment, at: LocalDateTime) =
    PhoneNotification(
      id = paymentId(money.key),
      at = at,
      title = BankProfiles.current.statements.paymentAppName,
      body = PaymentAppAnswers.ask(money),
      kind = PhoneKind.Money,
      extras = extras(BudgetSection.Overview),
      thread = THREAD,
    )

  private val BREAKS = Regex("[\\t\\r\\n]")

  private fun extras(section: BudgetSection) = mapOf(PhoneActions.PAGE to PAGE, PhoneActions.SECTION to section.name)
}

/**
 * What the budget has to say at one moment: [due] now and not said yet, [ahead] later, soonest first. [asking] holds
 * the ids that still ask something.
 */
class MoneyLook(val due: List<PhoneNotification>, val ahead: List<PhoneNotification>, private val asking: Set<String>) {
  /** The [shown] ones that were answered or let go, on any device, so they leave the phone's list. */
  fun answered(shown: Collection<String>): List<String> = shown.filter { MoneyNotifications.isMoney(it) && it !in asking }.distinct()
}

/** Where a phone that wakes up to check shows the budget's notifications (the Android app's MoneyNotifier); tests keep a list. */
interface MoneyCards {
  /** Whether notifications can be shown at all. While they can't, nothing is marked as said. */
  fun allowed(): Boolean

  /** The ids in the phone's list now. */
  fun shown(): List<String>

  /** [quiet] when the paired PC is in use and shows its own, so the phone doesn't buzz too. */
  fun show(notification: PhoneNotification, quiet: Boolean)

  fun clear(ids: List<String>)
}

/**
 * The budget's notifications on a phone, the same for both: Android asks [check] when it wakes and after a sync, and
 * the iPhone sets [look]'s ahead with the rest ([NotificationRefill]). Each is said once:
 *
 * - A wait is marked checked_in, which syncs, so the first device to say it's over is the only one. The PC does the same.
 * - A payment is asked about when it reaches this phone, and kept in [prefs] as seen. Its keys cover the same money read
 *   another way, so a sync that joins the two doesn't ask again. One read from a file here isn't asked about, since the
 *   import says so, nor are those already waiting the first time this runs or that came in over [ASK_DAYS] days ago.
 * - The pay calendar running out is said about a month before, in the day. Its last date is kept in the PC's own
 *   preference [PAY_CALENDAR_KEY], which syncs, so whichever device says it first is the only one.
 *
 * Nothing goes out in the quiet part of a night before an early start; it waits for the night's end, as on the PC.
 */
class MoneyNotices(private val budget: BudgetStore, private val evening: EveningStore, private val prefs: KeyValues) {
  private val lock = Mutex()
  private val seenLock = Mutex()

  init {
    budget.paymentsImported = { rows -> saw(rows.flatMap(::keysOf)) }
  }

  suspend fun look(): MoneyLook {
    val now = evening.now()
    val data = budget.current()
    val waits = waits(data, budget.zone)
    val furthest = waits.maxOfOrNull { now.date.daysUntil(it.second.date) } ?: 0
    val schedule = evening.bedtimeSchedule(furthest.coerceIn(NIGHTS, MAX_NIGHTS))

    val book = BudgetBook(data, budget.zone, now)
    val payments = data.repayments.map { it to book.repayment(it) }.filter { it.second.isWaiting }
    val lastPayDate = book.mainPaycheck()?.dates?.lastOrNull()?.takeIf { it >= now.date }

    val all =
      waits.filter { !it.first.checkedIn }.map { (row, ready) -> MoneyNotifications.wait(row, heldPastQuiet(schedule, ready, now)) } +
        unasked(payments, now).map { MoneyNotifications.payment(it, heldPastQuiet(schedule, now, now)) } +
        listOfNotNull(
          lastPayDate
            ?.takeIf { evening.preference(PAY_CALENDAR_KEY) != it.toString() }
            ?.let { MoneyNotifications.payCalendar(it, heldPastQuiet(schedule, inTheDay(it.minusDays(PAY_CALENDAR_DAYS), now), now)) }
        )
    val (ahead, due) = all.sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id }).partition { it.at.isAfter(now) }
    val asking =
      waits.map { MoneyNotifications.waitId(it.first.uid) } +
        payments.flatMap { (row, _) -> listOfNotNull(row.importKey, row.alsoKey).map(MoneyNotifications::paymentId) } +
        listOfNotNull(lastPayDate?.let(MoneyNotifications::payCalendarId))
    return MoneyLook(due, ahead, asking.toSet())
  }

  /** The waiting payments to ask about, newest first. A few at a time: the rest of a pile that came at once is left to Budget, which lists them all. */
  private suspend fun unasked(payments: List<Pair<RepaymentRow, PaymentAppRepayment>>, now: LocalDateTime): List<PaymentAppRepayment> {
    if (prefs.getString(SEEN_KEY) == null) {
      saw(payments.flatMap { keysOf(it.first) })
      return emptyList()
    }
    val seen = seen()
    val from = now.date.minusDays(ASK_DAYS)
    // One paid back in part was being answered on another device, so it isn't news.
    val fresh =
      payments
        .filter { (row, money) -> money.receivedOn >= from && money.shares.isEmpty() && keysOf(row).none { it in seen } }
        .sortedWith(compareByDescending<Pair<RepaymentRow, PaymentAppRepayment>> { it.second.receivedOn }.thenByDescending { it.first.id })
    if (fresh.size > MAX_QUESTIONS) saw(fresh.drop(MAX_QUESTIONS).flatMap { keysOf(it.first) })
    return fresh.take(MAX_QUESTIONS).map { it.second }
  }

  /** What tells a payment's money apart, whichever way it was read. */
  private fun keysOf(row: RepaymentRow): List<String> = listOfNotNull(row.importKey, row.alsoKey, row.sameMoney).map(::line).distinct()

  private fun line(key: String) = key.replace('\n', ' ')

  private fun seen(): Set<String> = prefs.getString(SEEN_KEY).orEmpty().split('\n').filter { it.isNotEmpty() }.toSet()

  /** Keeps payments as seen. True when none of these [keys] was. */
  private suspend fun saw(keys: List<String>): Boolean =
    seenLock.withLock {
      val seen = seen()
      prefs.putString(SEEN_KEY, (seen + keys).toList().takeLast(MAX_SEEN).joinToString("\n"))
      keys.none { it in seen }
    }

  /** Marks one as said. True only for the call that marked it, so it's shown once. */
  suspend fun take(id: String): Boolean {
    MoneyNotifications.waitOf(id)?.let { return budget.checkInWait(it) }
    MoneyNotifications.payCalendarOf(id)?.let { last ->
      if (evening.preference(PAY_CALENDAR_KEY) == last) return false
      evening.setPreference(PAY_CALENDAR_KEY, last)
      return true
    }
    if (!MoneyNotifications.isPayment(id) || seen().any { MoneyNotifications.paymentId(it) == id }) return false
    val row = budget.current().repayments.firstOrNull { MoneyNotifications.paymentId(it.importKey) == id } ?: return false
    return saw(keysOf(row))
  }

  /**
   * Shows what's due and clears what was answered, for a phone that wakes up to check. Before a wait, [pcShowsWaits]
   * asks whether the paired PC is in use, as for a bedtime stage: the PC says it too, so then the phone's goes quietly.
   * A failed ask counts as no. The PC shows nothing for the rest, so those go as usual.
   */
  suspend fun check(cards: MoneyCards, pcShowsWaits: suspend () -> Boolean = { false }) =
    lock.withLock {
      val look = look()
      look.answered(cards.shown()).takeIf { it.isNotEmpty() }?.let(cards::clear)
      if (!cards.allowed()) return@withLock
      for (notification in look.due) {
        val quiet = MoneyNotifications.waitOf(notification.id) != null && runCatching { pcShowsWaits() }.getOrDefault(false)
        if (take(notification.id)) cards.show(notification, quiet)
      }
    }

  /** When to look again, for the alarm. */
  suspend fun nextAt(): LocalDateTime? = look().ahead.firstOrNull()?.at

  /** Bought it or Let it go: the Budget page's own change, and its reply. Null for another button. */
  suspend fun answer(action: String, id: String): String? {
    val wait = MoneyNotifications.waitOf(id) ?: return null
    val decision =
      when (action) {
        PhoneActions.WAIT_BOUGHT -> BudgetOps.BOUGHT
        PhoneActions.WAIT_LET_GO -> BudgetOps.SKIPPED
        else -> return null
      }
    return budget.change { resolveWait(wait, decision) }?.text
  }

  /** The waits with no decision yet, and when each is over. One whose time can't be read is left out. */
  private fun waits(data: BudgetData, zone: TimeZone): List<Pair<WaitRow, LocalDateTime>> =
    data.waitList.filter { it.decision == null && it.uid.isNotEmpty() }.mapNotNull { row -> BudgetText.wallTime(row.addedAt, zone)?.let { row to it.plusHours(row.hours.toLong()) } }

  /** [day] in the morning, or now when that's past; not in the evening or at night, as nothing about it is urgent. */
  private fun inTheDay(day: LocalDate, now: LocalDateTime): LocalDateTime {
    val morning = maxOf(day, now.date).atTime(DAY_FROM)
    return when {
      morning.isAfter(now) -> morning
      now.time < DAY_UNTIL -> now
      else -> now.date.plusDays(1).atTime(DAY_FROM)
    }
  }

  /** When something due [at] goes out: then, or now when that's past, or the end of the quiet night it falls in. */
  private fun heldPastQuiet(schedule: BedtimeSchedule, at: LocalDateTime, now: LocalDateTime): LocalDateTime {
    val time = if (at.isAfter(now)) at else now
    return if (schedule.isQuiet(time)) schedule.plan(time).nightEnds else time
  }

  companion object {
    /** Where the payments this phone has seen are kept. */
    const val SEEN_KEY = "payment_questions_seen"

    /** How far back a payment is still worth asking about, as the PC's AskInDiscordDays. */
    const val ASK_DAYS = 14L
    private const val MAX_QUESTIONS = 3

    /** The last pay date the running out was said for: the PC's PayCalendarNoticeKey, in only_keys (sync/schema.json). */
    const val PAY_CALENDAR_KEY = "pay_calendar_notice"

    /** How long before the last date it's said, as the PC's PayCalendarNoticeDays. */
    const val PAY_CALENDAR_DAYS = 30L
    private val DAY_FROM = LocalTime(9, 0)
    private val DAY_UNTIL = LocalTime(21, 0)
    private const val MAX_SEEN = 600

    /** How many days of the schedule are read: enough for the furthest wait, within reason. */
    private const val NIGHTS = 3
    private const val MAX_NIGHTS = 14
  }
}
