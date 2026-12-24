package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.budget.StatementFile
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.budget.PayCalendarEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentEntity
import io.github.dl4p1n.waypoint.data.budget.ScheduleEntity
import io.github.dl4p1n.waypoint.data.budget.WaitEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.notify.NotificationRefillTest.FakeCenter
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The budget's notifications on both phones: set ahead (the iPhone's stand-in center) and shown when the phone wakes
 * (Android's stand-in cards). Everything is made up. Dec 7 2026 is a Monday.
 */
class MoneyNoticesTest {
  private var now = LocalDateTime(2026, 12, 7, 14, 30)

  @Test
  fun a_wait_says_it_is_over_in_the_pcs_words_with_the_budget_pages_buttons() = withPhone { phone ->
    val lamp = phone.wait("Desk lamp", 4_500, "2026-12-07T14:00:00", hours = 24, reason = "The old one flickers")
    phone.refill.refill()

    val set = phone.center.pending.getValue(MoneyNotifications.waitId(lamp))
    assertEquals(LocalDateTime(2026, 12, 8, 14, 0), set.at)
    assertEquals("Wait's over: Desk lamp", set.title)
    assertEquals("You wanted it: The old one flickers\nPrice: \$45.00\nStill want it?", set.body)
    assertEquals(mapOf(PhoneActions.PAGE to "Budget", PhoneActions.SECTION to "Waiting"), set.extras)
    assertEquals(listOf("Bought it", "Let it go"), phone.center.categories.single { it.id == set.category }.actions.map { it.title })
    assertEquals(1, phone.refill.last!!.money)
  }

  @Test
  fun a_wait_that_went_out_is_checked_in_and_never_said_again() = withPhone { phone ->
    val lamp = phone.wait("Desk lamp", 4_500, "2026-12-07T14:00:00", hours = 24)
    phone.refill.refill()
    assertFalse(phone.db.budget().allWaits().single().checkedIn)

    now = LocalDateTime(2026, 12, 8, 14, 0)
    phone.refill.refill()
    // Marked in the row, which syncs, so the PC and the other phone leave it alone. The card stays until it's answered.
    assertTrue(phone.db.budget().allWaits().single().checkedIn)
    assertEquals(listOf(MoneyNotifications.waitId(lamp)), phone.money())
    now = LocalDateTime(2026, 12, 9, 14, 0)
    phone.center.delivered.clear()
    phone.refill.refill()
    assertTrue(phone.money().isEmpty())
    assertTrue(phone.center.shown.none { it.kind == PhoneKind.Money })
  }

  @Test
  fun a_wait_said_on_another_device_is_not_set_or_shown_here() = withPhone { phone ->
    phone.wait("Desk lamp", 4_500, "2026-12-07T14:00:00", hours = 24, checkedIn = true)
    phone.wait("Board game", 3_000, "2026-12-05T10:00:00", hours = 24, checkedIn = true)
    phone.refill.refill()
    assertTrue(phone.center.pending.keys.none(MoneyNotifications::isMoney))
    assertTrue(phone.money().isEmpty())
  }

  @Test
  fun a_wait_that_was_over_before_it_synced_is_shown_at_once() = withPhone { phone ->
    val lamp = phone.wait("Desk lamp", 4_500, "2026-12-05T10:00:00", hours = 24)
    // A sync asks for a refill without the evening's check.
    phone.refill.refill(checkDue = false)
    assertEquals(listOf(MoneyNotifications.waitId(lamp)), phone.center.shown.map { it.id })
    phone.refill.refill()
    assertEquals(1, phone.center.shown.size)
  }

  @Test
  fun nothing_is_marked_while_notifications_are_off() = withPhone { phone ->
    phone.center.access = NotificationAccess.Denied
    phone.wait("Desk lamp", 4_500, "2026-12-05T10:00:00", hours = 24)
    phone.refill.refill()
    assertFalse(phone.db.budget().allWaits().single().checkedIn)
    val cards = Cards(allowed = false)
    phone.notices.check(cards)
    assertTrue(cards.log.isEmpty())
    assertFalse(phone.db.budget().allWaits().single().checkedIn)
  }

  @Test
  fun the_buttons_do_what_the_budget_page_does_without_opening_it() = withPhone { phone ->
    val lamp = MoneyNotifications.waitId(phone.wait("Desk lamp", 4_500, "2026-12-05T10:00:00", hours = 24))
    val game = MoneyNotifications.waitId(phone.wait("Board game", 3_000, "2026-12-05T11:00:00", hours = 24))
    phone.refill.refill()
    assertEquals("Desk lamp is off the wait list", phone.refill.answer(PhoneActions.WAIT_BOUGHT, lamp, emptyMap()))
    assertEquals("Board game is off the wait list", phone.refill.answer(PhoneActions.WAIT_LET_GO, game, emptyMap()))
    assertEquals(listOf(BudgetOps.BOUGHT, BudgetOps.SKIPPED), phone.db.budget().allWaits().map { it.decision })
    assertTrue(phone.money().isEmpty())
    // Pressed again on a card that hadn't gone yet: nothing changes.
    assertEquals("That's already off the wait list", phone.refill.answer(PhoneActions.WAIT_LET_GO, lamp, emptyMap()))
    assertEquals(listOf(BudgetOps.BOUGHT, BudgetOps.SKIPPED), phone.db.budget().allWaits().map { it.decision })
  }

  @Test
  fun a_wait_answered_anywhere_takes_its_notification_away() = withPhone { phone ->
    phone.wait("Desk lamp", 4_500, "2026-12-05T10:00:00", hours = 24)
    val game = phone.wait("Board game", 3_000, "2026-12-07T14:00:00", hours = 24)
    phone.refill.refill()
    assertEquals(1, phone.money().size)
    // As a sync leaves the rows once both were answered on the PC: one card is up, the other still set ahead.
    phone.db.budget().allWaits().forEach { phone.db.budget().updateWait(it.copy(decision = BudgetOps.SKIPPED)) }
    phone.refill.refill()
    assertTrue(phone.money().isEmpty())
    assertFalse(MoneyNotifications.waitId(game) in phone.center.pending)
  }

  @Test
  fun a_wait_over_in_a_quiet_night_goes_out_when_the_night_ends() = withPhone { phone ->
    // An 8:00 shift from home on Tuesday: bed at 11:15 PM, up at 7:15 AM.
    phone.earlyTuesday()
    phone.evening.setChoices(BedtimeChoices(quietAfterWrapUp = true))
    val lamp = phone.wait("Desk lamp", 4_500, "2026-12-07T02:00:00", hours = 24)
    phone.refill.refill()
    val nightEnds = phone.evening.bedtimeSchedule().plan(LocalDateTime(2026, 12, 8, 2, 0)).nightEnds
    assertEquals(nightEnds, phone.center.pending.getValue(MoneyNotifications.waitId(lamp)).at)

    // A phone that wakes up to check holds it too, and looks again then.
    now = LocalDateTime(2026, 12, 8, 2, 0)
    val cards = Cards()
    phone.notices.check(cards)
    assertTrue(cards.log.isEmpty())
    assertEquals(nightEnds, phone.notices.nextAt())
    now = nightEnds
    phone.notices.check(cards)
    assertEquals(listOf("show ${MoneyNotifications.waitId(lamp)}"), cards.log)
  }

  @Test
  fun a_phone_that_wakes_shows_each_wait_once_quietly_while_the_pc_is_in_use() = withPhone { phone ->
    val lamp = MoneyNotifications.waitId(phone.wait("Desk lamp", 4_500, "2026-12-07T10:30:00", hours = 4))
    val game = MoneyNotifications.waitId(phone.wait("Board game", 3_000, "2026-12-07T10:35:00", hours = 4))
    val cards = Cards()
    phone.notices.check(cards) { true }
    assertEquals(listOf("show $lamp quietly"), cards.log)
    assertEquals(LocalDateTime(2026, 12, 7, 14, 35), phone.notices.nextAt())

    now = LocalDateTime(2026, 12, 7, 14, 35)
    // The PC can't be asked: it rings here.
    phone.notices.check(cards) { error("no answer") }
    phone.notices.check(cards)
    assertEquals(listOf("show $lamp quietly", "show $game"), cards.log)
    assertNull(phone.notices.nextAt())

    phone.notices.answer(PhoneActions.WAIT_BOUGHT, lamp)
    phone.notices.check(cards)
    assertEquals("clear $lamp", cards.log.last())
    assertEquals(listOf(game), cards.shown())
  }

  @Test
  fun money_that_arrives_by_sync_is_asked_about_once() = withPhone { phone ->
    phone.notices.nextAt()
    phone.payment("payapp:1", 2_000, note = "Tacos")
    phone.refill.refill(checkDue = false)
    val asked = phone.center.shown.single()
    assertEquals(MoneyNotifications.paymentId("payapp:1"), asked.id)
    assertEquals("Tailspin Pay", asked.title)
    assertEquals("\$20.00 came in from Alex Example for Tacos on Dec 7. What was it?", asked.body)
    assertEquals(mapOf(PhoneActions.PAGE to "Budget", PhoneActions.SECTION to "Overview"), asked.extras)
    assertNull(asked.category)

    phone.refill.refill()
    phone.center.delivered.clear()
    phone.refill.refill()
    assertEquals(1, phone.center.shown.size)
    // The same money, read from a checking file on the other phone and joined by the next sync.
    val row = phone.db.budget().allRepayments().single()
    phone.db.budget().updateRepayment(row.copy(importKey = "checking:9", alsoKey = "payapp:1"))
    phone.refill.refill()
    assertEquals(1, phone.center.shown.size)
  }

  @Test
  fun a_payment_answered_on_another_device_takes_its_question_away() = withPhone { phone ->
    phone.notices.nextAt()
    phone.payment("payapp:1", 2_000)
    val cards = Cards()
    // Loud even while the PC is in use: the PC only shows it on its Budget page.
    phone.notices.check(cards) { true }
    val id = MoneyNotifications.paymentId("payapp:1")
    assertEquals(listOf("show $id"), cards.log)
    phone.db.budget().updateRepayment(phone.db.budget().allRepayments().single().copy(status = "moved"))
    phone.notices.check(cards)
    assertEquals(listOf("show $id", "clear $id"), cards.log)
  }

  @Test
  fun payments_already_waiting_old_ones_and_a_big_pile_are_left_to_the_budget_page() = withPhone { phone ->
    phone.payment("payapp:before", 1_000)
    val cards = Cards()
    phone.notices.check(cards)
    phone.payment("payapp:old", 1_000, on = "2026-11-20")
    phone.notices.check(cards)
    assertTrue(cards.log.isEmpty())

    for (day in 1..5) phone.payment("payapp:$day", 1_000L * day, on = "2026-12-0$day")
    phone.notices.check(cards)
    phone.notices.check(cards)
    assertEquals(listOf(5, 4, 3).map { "show ${MoneyNotifications.paymentId("payapp:$it")}" }.toSet(), cards.log.toSet())
    assertEquals(3, cards.log.size)
  }

  @Test
  fun a_payment_read_from_a_file_on_this_phone_is_not_asked_about_again() = withPhone { phone ->
    phone.notices.nextAt()
    val file = StatementFile.read("tailspin.csv", RepoFiles.text("shared/budget/import/tailspin-pay.csv").encodeToByteArray())
    assertTrue(phone.budget.importStatements(listOf(file)).questions > 0)
    val cards = Cards()
    phone.notices.check(cards)
    assertTrue(cards.log.isEmpty())
  }

  @Test
  fun a_payment_that_syncs_in_a_quiet_night_waits_for_its_end() = withPhone { phone ->
    phone.earlyTuesday()
    phone.evening.setChoices(BedtimeChoices(quietAfterWrapUp = true))
    phone.notices.nextAt()
    now = LocalDateTime(2026, 12, 8, 2, 0)
    phone.payment("payapp:1", 2_000)
    phone.refill.refill(checkDue = false)
    assertTrue(phone.center.shown.isEmpty())
    val set = phone.center.pending.getValue(MoneyNotifications.paymentId("payapp:1"))
    assertEquals(LocalDateTime(2026, 12, 8, 7, 15), set.at)
    now = set.at
    phone.refill.refill(checkDue = false)
    assertEquals(listOf(set.id), phone.money())
    phone.center.delivered.clear()
    phone.refill.refill(checkDue = false)
    assertTrue(phone.center.shown.isEmpty())
    assertFalse(set.id in phone.center.pending)
  }

  @Test
  fun a_pay_calendar_running_out_is_said_a_month_before_in_the_day() = withPhone { phone ->
    phone.payDates("2026-12-24", "2027-01-20")
    phone.refill.refill()
    val id = MoneyNotifications.payCalendarId(LocalDate(2027, 1, 20))
    val set = phone.center.pending.getValue(id)
    assertEquals(LocalDateTime(2026, 12, 21, 9, 0), set.at)
    assertEquals("Pay calendar", set.title)
    assertEquals(
      "Your pay calendar runs through Jan 20 2027. Drop next year's into the Ask window on your PC when you have it. Until then, forecasts go back to your usual pattern.",
      set.body,
    )
    assertEquals(mapOf(PhoneActions.PAGE to "Budget", PhoneActions.SECTION to "Payday"), set.extras)
    assertNull(phone.evening.preference(MoneyNotices.PAY_CALENDAR_KEY))

    now = LocalDateTime(2026, 12, 21, 9, 0)
    phone.refill.refill()
    assertEquals(listOf(id), phone.money())
    // Kept where the PC keeps it, so no other device says it again.
    assertEquals("2027-01-20", phone.evening.preference(MoneyNotices.PAY_CALENDAR_KEY))
    phone.center.delivered.clear()
    phone.refill.refill()
    assertTrue(phone.money().isEmpty())
    assertFalse(id in phone.center.pending)
  }

  @Test
  fun a_pay_calendar_said_on_another_device_or_already_over_is_not_said_here() = withPhone { phone ->
    phone.payDates("2026-12-04", "2026-12-24")
    phone.evening.setPreference(MoneyNotices.PAY_CALENDAR_KEY, "2026-12-24")
    val cards = Cards()
    phone.notices.check(cards)
    assertTrue(cards.log.isEmpty())
    assertNull(phone.notices.nextAt())

    // Last year's was the one said: this one is news, but not late in the evening.
    phone.evening.setPreference(MoneyNotices.PAY_CALENDAR_KEY, "2025-12-24")
    now = LocalDateTime(2026, 12, 7, 21, 30)
    phone.notices.check(cards)
    assertTrue(cards.log.isEmpty())
    assertEquals(LocalDateTime(2026, 12, 8, 9, 0), phone.notices.nextAt())
    now = LocalDateTime(2026, 12, 8, 9, 0)
    phone.notices.check(cards)
    phone.notices.check(cards)
    val id = MoneyNotifications.payCalendarId(LocalDate(2026, 12, 24))
    assertEquals(listOf("show $id"), cards.log)

    // Next year's dates came in: it's answered.
    phone.payDates("2027-12-22")
    phone.notices.check(cards)
    assertEquals("clear $id", cards.log.last())
    assertTrue(phone.notices.nextAt()!! > LocalDateTime(2027, 11, 1, 0, 0))
  }

  @Test
  fun the_pay_calendars_key_is_the_pcs_and_synced_in_the_schema() {
    val schema = Json.parseToJsonElement(RepoFiles.text("sync/schema.json")).jsonObject
    val preferences = schema.getValue("tables").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "preferences" }
    assertEquals("pay_calendar_notice", MoneyNotices.PAY_CALENDAR_KEY)
    assertTrue(MoneyNotices.PAY_CALENDAR_KEY in preferences.getValue("only_keys").jsonArray.map { it.jsonPrimitive.content })
  }

  @Test
  fun the_budgets_notifications_never_take_a_reminders_place() {
    fun at(id: String, minute: Int, kind: PhoneKind) = PhoneNotification(id, LocalDateTime(2026, 12, 7, 9 + minute / 60, minute % 60), id, "", kind)
    val reminders = (0 until 64).map { at("todo:$it", it + 10, PhoneKind.Todo) }
    val waits = (0 until 3).map { at("wait:$it", it, PhoneKind.Money) }

    // Full: every reminder keeps its place, with no note to open Waypoint on the budget's account.
    assertEquals(reminders, NotificationSchedule.merge(reminders, emptyList(), money = waits))
    // Two places free: the two soonest, in order.
    val some = NotificationSchedule.merge(reminders.take(62), emptyList(), money = waits)
    assertEquals(listOf("wait:0", "wait:1", "todo:0"), some.take(3).map { it.id })
    assertEquals(64, some.size)
    // Cut short already: the note stays last.
    val cut = NotificationSchedule.merge(reminders + at("todo:64", 100, PhoneKind.Todo), emptyList(), money = waits)
    assertEquals(NotificationSchedule.MORE_ID, cut.last().id)
    assertTrue(cut.none { it.kind == PhoneKind.Money })
  }

  /** Android's side, in memory. */
  private class Cards(private val allowed: Boolean = true) : MoneyCards {
    private val up = LinkedHashSet<String>()
    val log = ArrayList<String>()

    override fun allowed() = allowed

    override fun shown() = up.toList()

    override fun show(notification: PhoneNotification, quiet: Boolean) {
      up += notification.id
      log += "show ${notification.id}" + if (quiet) " quietly" else ""
    }

    override fun clear(ids: List<String>) {
      up -= ids.toSet()
      log += ids.map { "clear $it" }
    }
  }

  private class Phone(val db: WaypointDatabase, val center: FakeCenter, val refill: NotificationRefill, val notices: MoneyNotices, val evening: EveningStore, val budget: BudgetStore) {
    /** The budget's notifications in the phone's list. */
    fun money() = center.delivered.filter(MoneyNotifications::isMoney)

    /** Adds a wait and returns the uid it was given. */
    suspend fun wait(what: String, cents: Long, addedAt: String, hours: Int, reason: String? = null, checkedIn: Boolean = false): String {
      val id = db.budget().insertWait(WaitEntity(description = what, priceCents = cents, addedAt = addedAt, hours = hours, reason = reason, checkedIn = checkedIn))
      return db.budget().allWaits().single { it.id == id }.uid
    }

    /** Payment app money as a sync leaves it. */
    suspend fun payment(key: String, cents: Long, on: String = "2026-12-07", note: String? = null) {
      db.budget().insertRepayment(RepaymentEntity(importKey = key, payer = "Alex Example", cents = cents, note = note, receivedOn = on, sameMoney = key))
    }

    /** Pay dates read from a pay calendar on the PC, for the one paycheck. */
    suspend fun payDates(vararg dates: String) {
      val paycheck = db.budget().allSchedules().firstOrNull()?.id ?: db.budget().insertSchedule(ScheduleEntity(label = "Fabrikam paycheck", amountCents = 85_000, days = "10,25"))
      dates.forEach { db.budget().insertPayCalendar(PayCalendarEntity(scheduleId = paycheck, payOn = it)) }
    }

    suspend fun earlyTuesday() {
      evening.setWorkFromHome(true)
      evening.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0))
    }
  }

  private fun withPhone(block: suspend (Phone) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val prefs = MemoryKeyValues()
      val evening = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
      evening.setWeekOn(false)
      evening.setBriefingOn(false)
      val budget = BudgetStore(db, { now }, TimeZone.UTC)
      val notices = MoneyNotices(budget, evening, prefs)
      val center = FakeCenter { now }.apply { access = NotificationAccess.Allowed }
      val refill = NotificationRefill(center, PhoneReminders(db, { now }), evening, prefs, money = notices)
      runBlocking { block(Phone(db, center, refill, notices, evening, budget)) }
    } finally {
      db.close()
    }
  }
}
