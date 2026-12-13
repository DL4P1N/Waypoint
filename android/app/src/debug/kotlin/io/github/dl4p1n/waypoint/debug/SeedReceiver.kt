package io.github.dl4p1n.waypoint.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.budget.BudgetAccountEntity
import io.github.dl4p1n.waypoint.data.budget.BudgetCategoryEntity
import io.github.dl4p1n.waypoint.data.budget.CreditScoreEntity
import io.github.dl4p1n.waypoint.data.budget.ExpenseEntity
import io.github.dl4p1n.waypoint.data.budget.MerchantRuleEntity
import io.github.dl4p1n.waypoint.data.budget.NetWorthSnapshotEntity
import io.github.dl4p1n.waypoint.data.budget.OtherIncomeEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentShareEntity
import io.github.dl4p1n.waypoint.core.budget.PaymentAppAnswers
import io.github.dl4p1n.waypoint.data.budget.ScheduleEntity
import io.github.dl4p1n.waypoint.data.budget.WaitEntity
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Debug builds only. Fills To do (and, in demo, Notes and Budget) with made-up items for screenshots, or empties it:
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.SeedReceiver --es mode seed|clear
 */
class SeedReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        app.database.clearAllTables()
        when (intent.getStringExtra("mode")) {
          "clear" -> Unit
          "demo" -> demo(app)
          else -> seed(app)
        }
        app.alarms.rearm()
      } finally {
        pending.finish()
      }
    }
  }

  /** A made-up student's week to try the app with, and a reminder that rings two minutes from now. */
  private suspend fun demo(app: WaypointApp) {
    val repo = app.repository
    val now = repo.now()
    val today = now.toLocalDate()
    fun item(kind: ItemKind, title: String, days: Long?, time: LocalTime? = null) =
      Item(0, kind, title, days?.let { today.plusDays(it) }, time)

    val soon = now.plusMinutes(2)
    repo.add(Item(0, ItemKind.Reminder, "Stretch and get some water", soon.toLocalDate(), soon.toLocalTime().withSecond(0).withNano(0)))
    repo.add(item(ItemKind.Task, "Email the advisor about next term", -1))
    repo.add(item(ItemKind.Task, "Take out the recycling", 0).copy(recurrence = Recurrence(RecurrenceUnit.Week)))
    repo.add(item(ItemKind.Reminder, "Call the pharmacy", 0, LocalTime.of(16, 30)))
    val done = repo.add(item(ItemKind.Task, "Do the dishes", 0))
    repo.finish(done.id)
    repo.add(item(ItemKind.Deadline, "Essay draft for English 102", 1, LocalTime.of(23, 59)).copy(remindBeforeMinutes = 24 * 60))
    repo.add(item(ItemKind.Task, "Read chapter 6 for psych", 2))
    repo.add(item(ItemKind.Event, "Study group at the library", 3, LocalTime.of(18, 0)).copy(endTime = LocalTime.of(19, 30)))
    repo.add(item(ItemKind.Exam, "Statistics midterm", 8, LocalTime.of(10, 0)))
    repo.add(item(ItemKind.Reminder, "Pay the phone bill", 12, LocalTime.of(9, 0)).copy(recurrence = Recurrence(RecurrenceUnit.Month)))
    repo.add(item(ItemKind.Task, "Plan a weekend walk", null))
    repo.add(item(ItemKind.Task, "Pick up stamps", null))
    lists(app)
    todoExtras(app)
    notes(app)
    app.sessions.saveSpot(SpotForm("Made up history essay", "the second paragraph", "Find a quote for the intro", "", ""))
    history(app)
    budget(app)
    ScheduleDemo.fill(app)
  }

  /**
   * A made-up budget: categories with caps, a checking account and a card, a monthly budget, this month's purchases
   * (one read from the card), a paycheck every other week, bills, a savings goal, credit scores and a waiting purchase.
   */
  private suspend fun budget(app: WaypointApp) {
    val dao = app.database.budget()
    val now = app.repository.now()
    val today = now.toLocalDate()
    val monthStart = today.withDayOfMonth(1)
    fun day(back: Long) = today.minusDays(back).let { if (it < monthStart) monthStart else it }
    fun wall(at: java.time.LocalDateTime) = at.withNano(0).toString().let { if (it.length == 16) "$it:00" else it }

    listOf(Triple("Groceries", 32000L, "Week"), Triple("Meals out", 12000L, "Week"), Triple("Fun", 8000L, "Month"), Triple("Transport", 10000L, "Month"))
      .forEachIndexed { index, (name, cap, period) -> dao.insertCategory(BudgetCategoryEntity(name = name, monthlyCents = cap, period = period, position = index + 1)) }
    dao.insertAccount(BudgetAccountEntity(name = "Made-up Checking", kind = "Checking", balanceCents = 84250, updatedOn = today.toString(), position = 1))
    dao.insertAccount(BudgetAccountEntity(name = "Made-up Card", kind = "Card", balanceCents = 23540, updatedOn = today.minusDays(2).toString(), limitCents = 150000, closeDay = 20, autopayDay = 5, position = 2))
    dao.insertAccount(BudgetAccountEntity(name = "Made-up Savings", kind = "Savings", balanceCents = 61000, updatedOn = today.toString(), position = 3))
    dao.insertMerchantRule(MerchantRuleEntity(match = "made up market", category = "Groceries"))

    fun typed(title: String, cents: Long, category: String, back: Long, hour: Int = 12) =
      ExpenseEntity(title = title, dueDate = day(back).toString(), amountCents = cents, category = category, createdAt = wall(day(back).atTime(hour, 15)))
    dao.insertExpense(typed("Made up cafe", 450, "Meals out", 0, 9))
    dao.insertExpense(typed("Made up market", 4312, "Groceries", 1))
    dao.insertExpense(typed("Made up noodle bar", 1850, "Meals out", 2))
    dao.insertExpense(typed("Bus pass", 3000, "Transport", 3))
    dao.insertExpense(typed("Made up cinema", 1400, "Fun", 3))
    dao.insertExpense(typed("Made up market", 2675, "Groceries", 5))
    dao.insertExpense(typed("Made up bookshop", 2299, "", 2))
    dao.insertExpense(
      ExpenseEntity(
        title = "MADE UP PHARMACY #0412", dueDate = day(2).toString(), amountCents = 1125, category = "Groceries", importKey = "Made-up Card|${day(2)}|MADE UP PHARMACY|1125|1",
        account = "Made-up Card", createdAt = wall(now.minusDays(1)),
      )
    )
    // Last month, with enough purchases for the spending review, and meals out over its budget.
    val lastMonth = monthStart.minusMonths(1)
    listOf(
      "Made up market" to 6420L, "Made up noodle bar" to 3400L, "Made up market" to 5190L, "Bus pass" to 3000L, "Made up cinema" to 1600L,
      "Made up noodle bar" to 3650L, "Made up market" to 4870L, "Made up noodle bar" to 3100L, "Made up cafe" to 520L, "Made up market" to 3980L,
      "Made up noodle bar" to 2900L, "Made up cafe" to 610L,
    ).forEachIndexed { index, (title, cents) ->
      val on = lastMonth.plusDays(index * 2L + 1)
      val category = when (title) { "Bus pass" -> "Transport"; "Made up cinema" -> "Fun"; "Made up noodle bar", "Made up cafe" -> "Meals out"; else -> "Groceries" }
      dao.insertExpense(ExpenseEntity(title = title, dueDate = on.toString(), amountCents = cents, category = category, createdAt = wall(on.atTime(12, 0))))
    }
    dao.insertOtherIncome(OtherIncomeEntity(receivedOn = day(3).toString(), source = "tutoring", amountCents = 6000))

    // Payment app money: one waiting to say what it was, and one answered as paying back the noodle bar.
    dao.insertRepayment(
      RepaymentEntity(importKey = "app|demo-1", payer = "Alex Rivera", cents = 4000, note = "tacos and groceries", receivedOn = today.minusDays(1).toString(), sameMoney = "app|demo-1")
    )
    val noodles = dao.allExpenses().first { it.title == "Made up noodle bar" && it.dueDate == day(2).toString() }
    dao.insertRepayment(
      RepaymentEntity(importKey = "app|demo-2", payer = "Sam Lee", cents = 1850, note = "noodles", receivedOn = day(2).toString(), status = PaymentAppAnswers.PAID_BACK,
        answerId = DEMO_ANSWER, sameMoney = "app|demo-2",
      )
    )
    // The share carries its answer's ID, which is what makes it count.
    dao.insertRepaymentShare(RepaymentShareEntity(repaymentKey = "app|demo-2", itemUid = noodles.uid, cents = 1850, answerId = DEMO_ANSWER))

    val payday = generateSequence(today.plusDays(1)) { it.plusDays(1) }.first { it.dayOfWeek == java.time.DayOfWeek.FRIDAY }
    dao.insertSchedule(ScheduleEntity(label = "Paycheck", amountCents = 68000, days = "", earlierOnWeekend = true, pattern = "Biweekly", anchor = payday.toString(), addedOn = today.minusDays(40).toString()))
    dao.insertSchedule(ScheduleEntity(label = "Phone bill", amountCents = -4500, days = "12", pattern = "MonthDays", addedOn = today.minusDays(40).toString()))
    dao.insertSchedule(ScheduleEntity(label = "Made up streaming", amountCents = -1299, days = "18", pattern = "MonthDays", account = "Made-up Card", addedOn = today.minusDays(40).toString()))

    dao.insertCreditScore(CreditScoreEntity(onDate = today.minusDays(70).toString(), score = 698, source = "a made-up credit app", addedAt = wall(now.minusDays(70))))
    dao.insertCreditScore(CreditScoreEntity(onDate = today.minusDays(10).toString(), score = 712, source = "a made-up credit app", addedAt = wall(now.minusDays(10))))
    for (back in listOf(80L, 60L, 45L, 30L, 15L, 5L)) {
      val assets = 120000L + (80 - back) * 400
      dao.insertNetWorthSnapshot(NetWorthSnapshotEntity(day = today.minusDays(back).toString(), assetsCents = assets, owedCents = 26000L - back * 20, parts = "{}"))
    }
    dao.insertWait(WaitEntity(description = "Made up headphones", priceCents = 7900, addedAt = wall(now.minusHours(50)), hours = 48, reason = "for the bus rides"))
    dao.insertWait(WaitEntity(description = "Made up desk lamp", priceCents = 3400, addedAt = wall(now.minusHours(5)), hours = 48))

    val evening = app.database.evening()
    mapOf(
      "monthly_budget_cents" to "120000",
      "savings_goal_cents" to "100000",
      "savings_goal_by" to today.plusMonths(4).toString(),
      "savings_goal_set_on" to today.minusDays(20).toString(),
      "savings_goal_start_cents" to "40000",
    ).forEach { (key, value) -> evening.insertPreference(PreferenceEntity(value = value, uid = PreferenceEntity.uidFor(key))) }
  }

  /** A few things finished on earlier days, so History has rows from more than today. */
  private suspend fun history(app: WaypointApp) {
    val repo = app.repository
    val now = repo.now()
    val log = app.database.history()
    for ((title, daysAgo) in listOf("Wash the bike" to 2L, "Pay the water bill" to 2L, "Take vitamins" to 3L, "Sort old photos" to 4L)) {
      val done = repo.add(Item(0, ItemKind.Task, title, now.toLocalDate().minusDays(daysAgo)))
      repo.finish(done.id)
      log.forItem(done.id).lastOrNull()?.let {
        log.setAction(it.id, HistoryAction.DONE, Formats.storeMoment(now.minusDays(daysAgo).withHour(18 - daysAgo.toInt()))!!)
      }
      app.database.items().find(done.id)?.let { app.database.items().update(it.copy(doneAt = Formats.storeMoment(now.minusDays(daysAgo)))) }
    }
  }

  /**
   * What the To do page shows beyond plain rows: an event and a weekly call today, an exam in two days, an essay
   * with steps, a long capture with its whole text, and a filter of the user's own with two things in it.
   */
  private suspend fun todoExtras(app: WaypointApp) {
    val repo = app.repository
    val today = repo.now().toLocalDate()
    repo.add(Item(0, ItemKind.Event, "Made up dentist appointment", today, LocalTime.of(14, 0), LocalTime.of(15, 0)))
    repo.add(Item(0, ItemKind.Reminder, "Call home", today, LocalTime.of(18, 0), recurrence = Recurrence(RecurrenceUnit.Week)))
    repo.add(Item(0, ItemKind.Exam, "Made up chemistry quiz", today.plusDays(2), LocalTime.of(9, 0)))
    val essay = repo.add(Item(0, ItemKind.Deadline, "History essay", today.plusDays(1), LocalTime.of(17, 0)))
    val outline = repo.add(Item(0, ItemKind.Task, "Make an outline", parentItemId = essay.id))
    repo.finish(outline.id)
    for (step in listOf("Write the first draft", "Find two more sources", "Read it out loud")) repo.add(Item(0, ItemKind.Task, step, parentItemId = essay.id))
    repo.add(
      Item(
        0,
        ItemKind.Task,
        "Ask the made up landlord about the sink…",
        today,
        body = "Ask the made up landlord about the sink. It drips at night, and the cabinet under it is getting damp, so it may need a plumber before the weekend.",
      )
    )
    val filters = FilterRepository(app.database, TodoRepository.systemNow)
    filters.ensurePersonal()
    val work = filters.create("Work").filter ?: return
    repo.add(Item(0, ItemKind.Task, "Send the made up weekly report", today.plusDays(1), filterId = work.id))
    repo.add(Item(0, ItemKind.Task, "Book the team room", null, filterId = work.id))
  }

  /** A few made-up notes, one in a folder inside another. */
  private suspend fun notes(app: WaypointApp) {
    val notes = NotesRepository(app.database, Now { app.repository.now() })
    val school = notes.createFolder("School", null).id
    val psych = notes.createFolder("Psych 101", school).id
    notes.create(
      "Chapter 6 reading",
      lines(
        "## Memory", "", "Three stages:", "", "1. Encoding", "2. Storage", "3. Retrieval", "",
        "> Sleep helps **storage** more than cramming.", "", "- [ ] Make flash cards", "- [ ] Ask about the *spacing effect* in class",
      ),
      psych,
    )
    notes.create("Soup to try", lines("Lentils, carrots, an onion and some cumin. Simmer about 30 minutes."), null)
    notes.create(
      "Hike packing ideas",
      lines("# Hike packing ideas", "", "- Water, two bottles", "- Trail mix", "- Rain jacket", "", "- [ ] Charge the phone", "- [x] Find the map"),
      null,
    )
  }

  private fun lines(vararg text: String) = text.joinToString("\n", postfix = "\n")

  private suspend fun seed(app: WaypointApp) {
    val repo = app.repository
    val today = repo.now().toLocalDate()
    fun item(kind: ItemKind, title: String, days: Long?, time: LocalTime? = null) =
      Item(0, kind, title, days?.let { today.plusDays(it) }, time)

    repo.add(item(ItemKind.Task, "Return the made up library book", -2))
    repo.add(item(ItemKind.Reminder, "Call the made up dentist", 0, LocalTime.of(15, 0)))
    repo.add(item(ItemKind.Task, "Water the plants", 0).copy(recurrence = Recurrence(RecurrenceUnit.Day)))
    val done = repo.add(item(ItemKind.Task, "Fold the laundry", 0))
    repo.finish(done.id)
    repo.add(item(ItemKind.Deadline, "Lab report for Chem 101", 1, LocalTime.of(23, 59)))
    repo.add(item(ItemKind.Event, "Study group at the library", 3, LocalTime.of(18, 0)).copy(endTime = LocalTime.of(19, 30)))
    repo.add(item(ItemKind.Exam, "Made up biology midterm", 9, LocalTime.of(10, 0)))
    repo.add(item(ItemKind.Task, "Plan a weekend walk", null))
    repo.add(item(ItemKind.Task, "Pick up stamps", null))
    history(app)
    lists(app)
    todoExtras(app)
  }

  /** Shopping and two made-up lists, one with things checked, so Start over shows. */
  private suspend fun lists(app: WaypointApp) {
    val lists = app.lists
    lists.addToList(Lists.SHOPPING, listOf("Oat milk", "Bananas", "Dish soap"))
    lists.addToList("Packing", listOf("Sunscreen", "Phone charger", "Rain jacket", "Water bottle"))
    lists.addToList("Morning routine", listOf("Make the bed", "Drink a glass of water", "Stretch for five minutes"))
    val packing = lists.observeOverview().first().first { it.name == "Packing" }
    packing.entries.take(2).forEach { lists.setDone(it, true) }
  }

  private companion object {
    /** The made-up paid back answer's ID, on the demo payment and its share. */
    const val DEMO_ANSWER = "a1000000-0000-4000-8000-00000000de01"
  }
}
