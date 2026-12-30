package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.find.FoundPage
import io.github.dl4p1n.waypoint.find.FoundTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime

/**
 * The Budget page's changes, with the PC's checks and words (WaypointDatabase.Budget.cs, .Pay.cs, .Bills.cs,
 * .Savings.cs, .CreditScores.cs and BudgetView's forms). Cases follow the PC's BudgetTests.cs, BillTests.cs,
 * SavingsGoalTests.cs, CreditScoreTests.cs and ManualOpControlsTests.cs, on made-up data.
 */
class BudgetOpsTest {
  private val zone = TimeZone.of("America/Denver")
  private val today = LocalDate(2026, 11, 2)
  private val now = today.atTime(14, 30, 5)

  private fun ops(data: BudgetData = BudgetData(), at: LocalDateTime = now) = BudgetOps(data, at.date, at, zone)

  private fun purchase(id: Long, title: String, cents: Long, category: String? = "Food", canceled: Boolean = false, reimbursed: Long = 0, oneOff: Boolean = false) =
    ExpenseRow(id, title, today.toString(), cents, category, oneOff, reimbursed, createdAt = "${today}T12:00:00", canceled = canceled, uid = "u$id")

  private val food = CategoryRow("Food", 40000, position = 1, id = 1)
  private val fun_ = CategoryRow("Fun", null, position = 2, id = 2)

  // ---- Purchases ----

  @Test
  fun a_new_purchase_asks_for_what_it_was_and_how_much() {
    assertEquals(OpResult("What was it for?", true), ops().addExpense("  ", 500, null, today))
    assertEquals(OpResult("How much was it?", true), ops().addExpense("Made up market", null, null, today))
    assertEquals(OpResult("How much was it?", true), ops().addExpense("Made up market", 0, null, today))
  }

  @Test
  fun a_new_purchase_is_added_as_typed_with_the_time_it_was_written() {
    val result = ops(BudgetData(categories = listOf(food))).addExpense(" Made up market ", 1250, "food", today.minusDays(1))

    assertEquals("Added \$12.50 for Made up market", result.reply.text)
    assertFalse(result.reply.isAnswer)
    assertEquals(listOf(BudgetWrite.AddExpense("Made up market", today.minusDays(1), 1250, "Food", "2026-11-02T14:30:05")), result.writes)
  }

  @Test
  fun with_no_category_picked_the_merchant_rule_places_a_purchase_and_otherwise_it_waits_uncategorized() {
    val data = BudgetData(categories = listOf(food, fun_), merchantRules = listOf(MerchantRuleRow("market", "Fun"), MerchantRuleRow("made up market", "Food")))

    assertEquals("Food", (ops(data).addExpense("Made up market #4", 900, "", today).writes.single() as BudgetWrite.AddExpense).category)
    assertEquals("Fun", (ops(data).addExpense("Made up market #4", 900, "Fun", today).writes.single() as BudgetWrite.AddExpense).category)
    assertEquals(BudgetMath.UNCATEGORIZED, (ops(data).addExpense("Pixel Cinema", 900, null, today).writes.single() as BudgetWrite.AddExpense).category)
    // A category that isn't one of the budget's doesn't count.
    assertEquals(BudgetMath.UNCATEGORIZED, (ops(data).addExpense("Pixel Cinema", 900, "Rent", today).writes.single() as BudgetWrite.AddExpense).category)
  }

  @Test
  fun deleting_a_purchase_cancels_it_and_says_what_went_and_undo_brings_it_back() {
    val data = BudgetData(expenses = listOf(purchase(7, "CORNER MART OAKHAVEN ZZ", 1899), purchase(8, "Gone", 100, canceled = true)))

    val deleted = ops(data).deletePurchase(7)!!
    assertEquals("Deleted \$18.99 for Corner Mart", deleted.reply.text)
    assertEquals(listOf(BudgetWrite.SetCanceled(7, true)), deleted.writes)
    assertNull(ops(data).deletePurchase(8))
    assertNull(ops(data).deletePurchase(99))
    assertEquals(listOf(BudgetWrite.SetCanceled(7, false)), ops(data).undoDeletePurchase(7).writes)
  }

  @Test
  fun taking_back_a_purchase_just_added_says_so() {
    val data = BudgetData(expenses = listOf(purchase(7, "Made up market", 1899), purchase(8, "Gone", 100, canceled = true)))

    assertEquals("Took it back off the budget", ops(data).takeBack(7).reply.text)
    assertEquals(OpResult("That purchase is already gone"), ops(data).takeBack(8))
  }

  @Test
  fun changing_one_purchases_category_moves_only_that_purchase_and_teaches_nothing() {
    // Both clean to "Uber": a ride and the dinner being fixed now.
    val data = BudgetData(categories = listOf(food, fun_), expenses = listOf(purchase(3, "UBER   TRIP", 1800), purchase(4, "UBER   EATS", 2400)))

    val result = ops(data).categorizePurchase(4, "fun")

    assertEquals("Moved this Uber purchase to Fun", result.reply.text)
    assertEquals(listOf(BudgetWrite.SetExpenseCategory(4, "Fun")), result.writes)
    assertEquals(OpResult("There's no Rent category"), ops(data).categorizePurchase(3, " Rent "))
    assertEquals(OpResult("Couldn't find that purchase"), ops(data).categorizePurchase(42, "Fun"))
  }

  @Test
  fun changing_the_category_for_every_one_of_a_merchant_teaches_it_by_its_clean_name_and_says_how_many_moved() {
    val data = BudgetData(
      categories = listOf(food, fun_),
      expenses = listOf(purchase(3, "PIXEL CINEMA 0004412 ZZ", 1500), purchase(4, "Pixel Cinema", 900), purchase(5, "Made up market", 2000)),
    )

    val result = ops(data).categorizeMerchant(3, "fun")

    assertEquals("Pixel Cinema now counts as Fun (2 moved)", result.reply.text)
    assertEquals(
      listOf(BudgetWrite.SaveMerchantRule("pixel cinema", "Fun"), BudgetWrite.CategorizeMatching("pixel cinema", "Fun"), BudgetWrite.SetExpenseCategory(3, "Fun")),
      result.writes,
    )
    assertEquals(OpResult("There's no Rent category"), ops(data).categorizeMerchant(3, " Rent "))
    assertEquals(OpResult("Couldn't find that purchase"), ops(data).categorizeMerchant(42, "Fun"))
    assertEquals("Change category for every Pixel Cinema", BudgetOps.everyLabel("PIXEL CINEMA 0004412 ZZ"))
  }

  @Test
  fun a_merchants_rule_only_covers_names_where_a_word_starts_with_it() {
    // "art" is inside Walmart, Kmart and Party City, which have nothing to do with an art shop.
    val titles = listOf("Art", "ART SUPPLY CO #4", "WALMART #55", "KMART 0042", "PARTY CITY")
    val data = BudgetData(categories = listOf(food, fun_), expenses = titles.mapIndexed { at, title -> purchase(at + 1L, title, 500) })

    val result = ops(data).categorizeMerchant(1, "Fun")

    assertEquals("Art now counts as Fun (2 moved)", result.reply.text)
    val moving = result.writes.filterIsInstance<BudgetWrite.CategorizeMatching>().single()
    assertEquals(listOf(true, true, false, false, false), titles.map(moving::covers))
    // The rule goes on the same way for what's typed later.
    val taught = data.copy(merchantRules = listOf(MerchantRuleRow("art", "Fun")))
    assertEquals(BudgetMath.UNCATEGORIZED, (ops(taught).addExpense("WALMART #71", 2500, null, today).writes.single() as BudgetWrite.AddExpense).category)
    assertEquals("Fun", (ops(taught).addExpense("ARTS AND CRAFTS", 700, null, today).writes.single() as BudgetWrite.AddExpense).category)

    val cases = listOf(
      Triple("uber   trip", "uber", true), Triple("sq *uber eats", "uber", true), Triple("trader joes #12", "trader joe", true),
      Triple("target00012345", "target", true), Triple("walmart #55", "art", false), Triple("party city", "art", false),
      Triple("caf\u00e9 roma", "caf\u00e9", true), Triple("grancaf\u00e9 roma", "caf\u00e9", false), Triple("shop 7-eleven", "7-eleven", true),
      Triple("x7-eleven", "7-eleven", true), Triple("anything", "", false),
    )
    for ((title, rule, covers) in cases) assertEquals(covers, MerchantName.ruleCovers(title, rule), "$rule in $title")
  }

  @Test
  fun a_purchase_can_be_marked_one_off_and_counted_again() {
    val data = BudgetData(expenses = listOf(purchase(4, "Made up market", 6000)))

    assertEquals("Made up market won't count against your budgets", ops(data).markPurchaseOneOff(4, true).reply.text)
    assertEquals(listOf(BudgetWrite.SetOneOff(4, true)), ops(data).markPurchaseOneOff(4, true).writes)
    assertEquals("Made up market counts against your budgets again", ops(data).markPurchaseOneOff(4, false).reply.text)
    assertEquals(OpResult("Couldn't find that purchase"), ops(data).markPurchaseOneOff(5, true))
  }

  @Test
  fun a_repayment_is_never_more_than_the_purchase_cost() {
    val data = BudgetData(expenses = listOf(purchase(4, "Made up market", 6000, reimbursed = 1000)))

    assertEquals(OpResult("How much was paid back?", true), ops(data).recordRepayment(4, null))
    assertEquals(OpResult("How much was paid back?", true), ops(data).recordRepayment(4, 0))
    val repaid = ops(data).recordRepayment(4, 2500)
    assertEquals("Marked \$25.00 repaid on Made up market", repaid.reply.text)
    assertEquals(listOf(BudgetWrite.SetReimbursed(4, 3500)), repaid.writes)
    assertEquals(listOf(BudgetWrite.SetReimbursed(4, 6000)), ops(data).recordRepayment(4, 9000).writes)
    assertEquals(OpResult("Couldn't find that purchase"), ops(data).recordRepayment(9, 100))
  }

  @Test
  fun a_repayment_can_be_undone_and_taken_back() {
    val data = BudgetData(expenses = listOf(purchase(4, "Made up market", 6000, reimbursed = 1000), purchase(5, "Made up cinema", 2400)))

    // Undo puts back what was recorded before, not nothing.
    val undo = ops(data).recordRepayment(4, 2500).reply.undo!!
    val undone = ops(data.copy(expenses = listOf(purchase(4, "Made up market", 6000, reimbursed = 3500)))).undo()!!
    assertEquals("\$10.00 is marked repaid on Made up market", undone.reply.text)
    assertEquals(listOf(BudgetWrite.SetReimbursed(4, 1000)), undone.writes)

    val taken = ops(data).takeBackRepayment(4)
    assertEquals("Took back \$10.00 repaid on Made up market", taken.reply.text)
    assertEquals(listOf(BudgetWrite.SetReimbursed(4, 0)), taken.writes)
    val back = ops(data.copy(expenses = listOf(purchase(4, "Made up market", 6000)))).run(taken.reply.undo!!)!!
    assertEquals(listOf(BudgetWrite.SetReimbursed(4, 1000)), back.writes)

    // Nothing recorded: only payment app money could have repaid it, and that's taken back where it was answered.
    assertEquals(OpResult(BudgetOps.NOTHING_RECORDED), ops(data).takeBackRepayment(5))
    assertEquals(OpResult("Couldn't find that purchase"), ops(data).takeBackRepayment(9))
    assertEquals("Nothing is marked repaid on Made up market now", ops(data).setRecordedRepayment(4, 0).reply.text)
    assertEquals(listOf(BudgetWrite.SetReimbursed(4, 6000)), ops(data).setRecordedRepayment(4, 9000).writes)
  }

  // ---- Categories ----

  @Test
  fun a_new_category_needs_a_name_nobody_else_has() {
    val data = BudgetData(categories = listOf(food))

    assertEquals(OpResult("It needs a name.", true), ops(data).addCategory(" ", null, BudgetPeriod.Month))
    assertEquals(OpResult("There's already a food category.", true), ops(data).addCategory("food", null, BudgetPeriod.Month))
    assertEquals("Added Fun", ops(data).addCategory("Fun", null, BudgetPeriod.Month).reply.text)
    val weekly = ops(data).addCategory(" Groceries ", 32000, BudgetPeriod.Week)
    assertEquals("Added Groceries with \$320.00 a month", weekly.reply.text)
    assertEquals(listOf(BudgetWrite.SaveCategory("Groceries", 32000, BudgetPeriod.Week)), weekly.writes)
  }

  @Test
  fun setting_a_budget_keeps_the_category_name_and_how_it_is_watched() {
    val data = BudgetData(categories = listOf(food.copy(period = "Week")))

    val result = ops(data).setCap("food", 45000)
    assertEquals("Food budget is now \$450.00 a month", result.reply.text)
    assertEquals(listOf(BudgetWrite.SaveCategory("Food", 45000, BudgetPeriod.Week)), result.writes)
    assertEquals(OpResult("How much a month?", true), ops(data).setCap("Food", null))
  }

  @Test
  fun a_category_can_be_watched_by_the_week_or_the_month() {
    val data = BudgetData(categories = listOf(food))

    assertEquals("Food is now weekly", ops(data).setPeriod("Food", "week").reply.text)
    assertEquals(listOf(BudgetWrite.SaveCategory("Food", 40000, BudgetPeriod.Week)), ops(data).setPeriod("food", "week").writes)
    assertEquals("Food is now monthly", ops(data).setPeriod("Food", "month").reply.text)
    assertEquals(OpResult("Couldn't update Rent"), ops(data).setPeriod("Rent", "week"))
  }

  @Test
  fun renaming_a_category_moves_its_purchases_and_merges_into_one_already_there() {
    val data = BudgetData(categories = listOf(food, fun_))

    val renamed = ops(data).renameCategory("Food", " Groceries ")
    assertEquals("Food is now Groceries", renamed.reply.text)
    assertEquals(listOf(BudgetWrite.MoveCategory("Food", "Groceries")), renamed.writes)
    assertEquals(listOf(BudgetWrite.MoveCategory("Food", "Fun")), ops(data).renameCategory("Food", "fun").writes)
    assertEquals(OpResult("Couldn't update Rent"), ops(data).renameCategory("Rent", "Home"))
  }

  // ---- Balances ----

  private val checking = AccountRow("Made-up Checking", "Checking", 40000, "2026-10-30", position = 1, id = 1)
  private val card = AccountRow("Made-up Card", "Card", 12000, "2026-10-30", limitCents = 100000, closeDay = 20, autopayDay = 10, position = 2, id = 2)

  @Test
  fun a_balance_set_today_keeps_the_moment_it_was_set() {
    val result = ops(BudgetData(accounts = listOf(checking, card))).setBalance("card", 15000)

    assertEquals("Made-up Card is now \$150.00", result.reply.text)
    val saved = (result.writes.single() as BudgetWrite.SaveAccount).account
    assertEquals(15000, saved.balanceCents)
    assertEquals("2026-11-02", saved.updatedOn)
    assertEquals("2026-11-02T14:30:05.0000000-07:00", saved.setAt)
    assertEquals(100000L, saved.limitCents)
    assertEquals(OpResult("Couldn't update Savings"), ops(BudgetData(accounts = listOf(checking))).setBalance("Savings", 100))
  }

  @Test
  fun the_balance_form_asks_for_what_is_missing_and_can_add_an_account() {
    val data = BudgetData(accounts = listOf(checking))

    assertEquals(OpResult("What's the balance now?", true), ops(data).setBalanceForm("Made-up Checking", false, "", null, null))
    assertEquals(OpResult("Which account?", true), ops(data).setBalanceForm(null, false, "", null, 100))
    assertEquals(OpResult("What's the account called?", true), ops(data).setBalanceForm(null, true, "", AccountKind.Savings, 100))
    val added = ops(data).setBalanceForm(null, true, "Made-up Savings", AccountKind.Savings, 25000)
    assertEquals("Added Made-up Savings at \$250.00", added.reply.text)
    assertEquals("Savings", (added.writes.single() as BudgetWrite.SaveAccount).account.kind)
    // The same name again sets that account instead of adding another.
    assertEquals("Made-up Checking is now \$5.00", ops(data).setBalanceForm(null, true, "made-up checking", AccountKind.Card, 500).reply.text)
  }

  // ---- Income and the wait list ----

  @Test
  fun other_income_says_what_to_set_aside_for_taxes() {
    assertEquals(OpResult("Where did it come from?", true), ops().addIncome("", 100))
    assertEquals(OpResult("How much was it?", true), ops().addIncome("tutoring", null))
    val result = ops().addIncome("tutoring", 12050)
    assertEquals("Logged \$120.50 from tutoring. Set aside about \$30.12 for taxes", result.reply.text)
    assertEquals(listOf(BudgetWrite.AddIncome(today, "tutoring", 12050)), result.writes)
  }

  @Test
  fun a_waiting_purchase_needs_a_name_a_price_and_whole_hours() {
    assertEquals(OpResult("What is it?", true), ops().addWait("", 100, "48", ""))
    assertEquals(OpResult("About how much is it?", true), ops().addWait("Made up headphones", null, "48", ""))
    assertEquals(OpResult("How many hours should it wait?", true), ops().addWait("Made up headphones", 8000, "1.5", ""))
    assertEquals(OpResult("How many hours should it wait?", true), ops().addWait("Made up headphones", 8000, "0", ""))
    val result = ops().addWait("Made up headphones", 8000, "24", "for the bus")
    assertEquals("Made up headphones is on the wait list for 24 hours", result.reply.text)
    assertEquals(listOf(BudgetWrite.AddWait("Made up headphones", 8000, "2026-11-02T14:30:05", 24, "for the bus")), result.writes)
  }

  @Test
  fun a_waiting_purchase_comes_off_the_list_once() {
    val data = BudgetData(waitList = listOf(WaitRow(5, "Made up headphones", 8000, "2026-10-30T09:00:00"), WaitRow(6, "Lamp", 2000, "2026-10-30T09:00:00", decision = "skipped")))

    assertEquals("Made up headphones is off the wait list", ops(data).resolveWaitItem(5, BudgetOps.BOUGHT).reply.text)
    assertEquals(listOf(BudgetWrite.SetWaitDecision(5, "skipped")), ops(data).resolveWaitItem(5, BudgetOps.SKIPPED).writes)
    assertEquals(OpResult("That's already off the wait list"), ops(data).resolveWaitItem(6, BudgetOps.SKIPPED))
  }

  @Test
  fun how_long_new_waits_last_is_a_whole_number_of_hours() {
    val tooLong = OpResult("It can wait up to 8760 hours, which is a year.", true)
    assertEquals(tooLong, ops().setDefaultWaitHours("999999999"))
    assertEquals(tooLong, ops().addWait("Made up headphones", 8000, "999999999", ""))
    assertEquals(OpResult("How many hours should the wait list wait?", true), ops().setDefaultWaitHours("two"))
    assertEquals(OpResult("How many hours should the wait list wait?", true), ops().setDefaultWaitHours("-3"))
    val result = ops().setDefaultWaitHours(" 72 ")
    assertEquals("New wait list items will wait 72 hours", result.reply.text)
    assertEquals(listOf(BudgetWrite.SetPreference("wait_hours", "72")), result.writes)
  }

  // ---- Pay ----

  @Test
  fun a_pay_schedule_asks_for_what_it_needs() {
    assertEquals(OpResult("How often do you get paid: weekly, every other week, twice a month, or monthly?", true), ops().setPaySchedule(null, emptyList(), 100, today))
    assertEquals(OpResult("What date is your next payday?", true), ops().setPaySchedule("biweekly", emptyList(), 100, null))
    assertEquals(OpResult("Which two days of the month do you get paid?", true), ops().setPaySchedule("twice_monthly", listOf("1"), 100, null))
    assertEquals(OpResult("About how much is each paycheck?", true), ops().setPaySchedule("weekly", emptyList(), null, today))
  }

  @Test
  fun a_first_pay_schedule_is_added_as_the_paycheck() {
    val result = ops().setPaySchedule("biweekly", emptyList(), 85000, LocalDate(2026, 11, 6))

    assertEquals("Paycheck is now \$850.00 every other week, next expected Nov 6", result.reply.text)
    val row = (result.writes.single() as BudgetWrite.AddSchedule).row
    assertEquals("Paycheck", row.label)
    assertEquals("Biweekly", row.pattern)
    assertEquals("2026-11-06", row.anchor)
    assertTrue(row.earlierOnWeekend)
    assertEquals("2026-11-02", row.addedOn)
  }

  @Test
  fun changing_the_pay_schedule_keeps_the_paycheck_and_its_amount_and_drops_its_calendar() {
    val pay = ScheduleRow(3, "Paycheck", 85000, "10,25", earlierOnWeekend = true)
    val result = ops(BudgetData(schedule = listOf(pay))).setPaySchedule("monthly", emptyList(), null, LocalDate(2026, 11, 15))

    assertEquals("Paycheck is now \$850.00 on the 15th of each month, next expected Nov 13", result.reply.text)
    assertEquals(listOf(BudgetWrite.UpdatePaycheck(3, 85000, "15", PayPattern.MonthDays, null), BudgetWrite.ClearPayCalendar(3)), result.writes)
  }

  /** The pay form saved back with the next payday as it was shown, and only a new amount. */
  private fun savedUnchanged(pay: ScheduleRow, day: LocalDate): BudgetWrite.UpdatePaycheck {
    val data = BudgetData(schedule = listOf(pay))
    val form = BudgetBook(data, zone, null).payScheduleForm(day)!!
    val result = BudgetOps(data, day, day.atTime(9, 0), zone).setPaySchedule(form.pattern, emptyList(), 90000, form.next)
    return result.writes.filterIsInstance<BudgetWrite.UpdatePaycheck>().single()
  }

  @Test
  fun saving_the_pay_form_with_only_a_new_amount_keeps_paydays_on_their_weekday() {
    // Fridays from Dec 11. Christmas is a Friday, so the form shows Thursday Dec 24 as the next payday.
    val day = LocalDate(2026, 12, 20)
    for (pattern in listOf("Biweekly", "Weekly")) {
      val pay = ScheduleRow(3, "Paycheck", 85000, "", earlierOnWeekend = true, pattern = pattern, anchor = "2026-12-11")
      assertEquals(LocalDate(2026, 12, 24), BudgetBook(BudgetData(schedule = listOf(pay)), zone, null).payScheduleForm(day)!!.next)

      assertEquals(BudgetWrite.UpdatePaycheck(3, 90000, "", PayPattern.valueOf(pattern), LocalDate(2026, 12, 11)), savedUnchanged(pay, day))
    }
  }

  @Test
  fun saving_the_pay_form_in_a_short_month_keeps_the_31st() {
    val pay = ScheduleRow(3, "Paycheck", 85000, "31", earlierOnWeekend = true)
    val day = LocalDate(2028, 2, 10)
    assertEquals(LocalDate(2028, 2, 29), BudgetBook(BudgetData(schedule = listOf(pay)), zone, null).payScheduleForm(day)!!.next)

    assertEquals(BudgetWrite.UpdatePaycheck(3, 90000, "31", PayPattern.MonthDays, null), savedUnchanged(pay, day))
  }

  @Test
  fun a_payday_the_person_changed_becomes_the_new_schedule() {
    val fridays = ScheduleRow(3, "Paycheck", 85000, "", earlierOnWeekend = true, pattern = "Biweekly", anchor = "2026-12-11")
    val moved = ops(BudgetData(schedule = listOf(fridays))).setPaySchedule("biweekly", emptyList(), null, LocalDate(2026, 12, 23))
    assertEquals(BudgetWrite.UpdatePaycheck(3, 85000, "", PayPattern.Biweekly, LocalDate(2026, 12, 23)), moved.writes.first())

    val last = ScheduleRow(3, "Paycheck", 85000, "31", earlierOnWeekend = true)
    val earlier = ops(BudgetData(schedule = listOf(last))).setPaySchedule("monthly", emptyList(), null, LocalDate(2027, 2, 27))
    assertEquals(BudgetWrite.UpdatePaycheck(3, 85000, "27", PayPattern.MonthDays, null), earlier.writes.first())
  }

  @Test
  fun a_one_off_deposit_is_expected_on_its_day() {
    assertEquals(OpResult("How much is coming, and on what date?", true), ops().addExpectedDeposit(null, null, today))
    val result = ops().addExpectedDeposit(null, 60000, LocalDate(2026, 11, 20))
    assertEquals("Expecting \$600.00 from Deposit on Nov 20", result.reply.text)
    assertEquals("Once", (result.writes.single() as BudgetWrite.AddSchedule).row.pattern)
  }

  @Test
  fun i_got_paid_without_an_hourly_rate_counts_the_flat_amount_even_with_shifts() {
    val pay = ScheduleRow(3, "Paycheck", 85000, "", pattern = "Biweekly", anchor = "2026-11-03")
    val shifts = listOf(WorkHourRow("Monday", "09:00", "17:00"))
    assertEquals("Got it, \$850.00 paycheck counted", ops(BudgetData(schedule = listOf(pay), workHours = shifts)).confirmPayTyped(null).reply.text)
    // With a rate, the shifts in the period make the amount instead.
    val estimated = ops(BudgetData(schedule = listOf(pay), workHours = shifts, preferences = mapOf("hourly_rate" to "20.00"))).confirmPayTyped(null).reply.text
    assertFalse(estimated.contains("\$850.00"), estimated)
  }

  @Test
  fun i_got_paid_counts_the_paycheck_due_around_today_once() {
    val pay = ScheduleRow(3, "Paycheck", 85000, "", pattern = "Biweekly", anchor = "2026-11-03")
    val data = BudgetData(schedule = listOf(pay))

    val result = ops(data).confirmPayTyped(null)
    assertEquals("Got it, \$850.00 paycheck counted", result.reply.text)
    assertEquals(
      listOf(
        BudgetWrite.AddCheckingActivity(CheckingActivityRow("typed|Paycheck|2026-11-03", "2026-11-02", "Paycheck (typed 2026-11-02T14:30:05)", 85000)),
        BudgetWrite.RecordDeposit(PayDepositRow("Paycheck", "2026-11-03", "2026-11-02", 85000, "typed|Paycheck|2026-11-03")),
      ),
      result.writes,
    )
    assertEquals("Got it, \$800.00 paycheck counted", ops(data).confirmPayTyped(80000).reply.text)

    val counted = data.copy(payDeposits = listOf(PayDepositRow("Paycheck", "2026-11-03", "2026-11-02", 85000, "typed|Paycheck|2026-11-03")))
    assertEquals(OpResult("Your Nov 3 paycheck is already counted"), ops(counted).confirmPayTyped(null))
    assertEquals(
      OpResult("I don't see a paycheck expected around now. If it's other income, tell me where it came from.", true),
      ops(BudgetData(schedule = listOf(pay.copy(anchor = "2026-11-12")))).confirmPayTyped(null),
    )
  }

  // ---- Bills ----

  @Test
  fun a_bill_asks_for_its_name_amount_and_when() {
    assertEquals(OpResult("What's the bill called?", true), ops().setBill(" ", 100, "monthly", emptyList(), null, null))
    assertEquals(OpResult("About how much is phone bill?", true), ops().setBill("phone bill", null, "monthly", emptyList(), null, null))
    assertEquals(OpResult("What day of the month is phone bill due?", true), ops().setBill("phone bill", 4500, "monthly", emptyList(), null, null))
    assertEquals(OpResult("What date is phone bill next due?", true), ops().setBill("phone bill", 4500, "weekly", emptyList(), null, null))
  }

  @Test
  fun a_monthly_bill_on_a_card_says_when_it_is_next_due() {
    val data = BudgetData(accounts = listOf(checking, card))

    val result = ops(data).setBill("Phone bill", 4500, "monthly", listOf("12"), null, "Made-up Card")
    assertEquals("Phone bill is \$45.00 on the 12th of each month on Made-up Card, next due Nov 12", result.reply.text)
    val row = (result.writes.single() as BudgetWrite.AddSchedule).row
    assertEquals(-4500, row.amountCents)
    assertEquals("12", row.days)
    assertEquals("Made-up Card", row.account)
    assertEquals(
      OpResult("Which card is Phone bill charged to: Made-up Card, or checking?", true),
      ops(data).setBill("Phone bill", 4500, "monthly", listOf("12"), null, "Other card"),
    )
  }

  @Test
  fun the_same_bill_name_changes_that_bill_and_a_bill_can_be_removed() {
    val bill = ScheduleRow(9, "Phone bill", -4500, "12")
    val data = BudgetData(schedule = listOf(bill))

    val changed = ops(data).setBill("phone BILL", 5000, "weekly", emptyList(), LocalDate(2026, 11, 4), null)
    assertEquals("Phone bill is \$50.00 every week, next due Nov 4", changed.reply.text)
    assertEquals(listOf(BudgetWrite.UpdateBill(9, -5000, "", PayPattern.Weekly, LocalDate(2026, 11, 4), null)), changed.writes)

    assertEquals("Removed Phone bill from your bills", ops(data).removeBill("Phone bill").reply.text)
    assertEquals(listOf(BudgetWrite.DeleteBill(9)), ops(data).removeBill("phone").writes)
    assertEquals(OpResult("Which bill: Phone bill?", true), ops(data).removeBill(null))
    assertEquals(OpResult("There are no bills to remove.", true), ops().removeBill("rent"))
  }

  @Test
  fun changing_a_bill_without_naming_its_card_keeps_the_card() {
    val bill = ScheduleRow(9, "Phone plan", -4500, "12", account = "Made-up Card")
    val data = BudgetData(accounts = listOf(checking, card), schedule = listOf(bill))

    val changed = ops(data).setBill("Phone plan", 5000, "monthly", listOf("12"), null, null)

    assertEquals("Phone plan is \$50.00 on the 12th of each month on Made-up Card, next due Nov 12", changed.reply.text)
    assertEquals(listOf(BudgetWrite.UpdateBill(9, -5000, "12", PayPattern.MonthDays, null, "Made-up Card")), changed.writes)
    // A new day with no card named keeps it too, and so does a blank name.
    assertEquals(listOf(BudgetWrite.UpdateBill(9, -5000, "14", PayPattern.MonthDays, null, "Made-up Card")), ops(data).setBill("Phone plan", 5000, "monthly", listOf("14"), null, " ").writes)
  }

  @Test
  fun saying_checking_or_debit_moves_a_bill_off_its_card() {
    val bill = ScheduleRow(9, "Phone plan", -4500, "12", account = "Made-up Card")
    val data = BudgetData(accounts = listOf(checking, card), schedule = listOf(bill))

    for (account in listOf("checking", "Debit", BudgetOps.BILL_FROM_CHECKING)) {
      val changed = ops(data).setBill("Phone plan", 5000, "monthly", listOf("12"), null, account)

      assertEquals("Phone plan is \$50.00 on the 12th of each month, next due Nov 12", changed.reply.text)
      assertEquals(listOf(BudgetWrite.UpdateBill(9, -5000, "12", PayPattern.MonthDays, null, null)), changed.writes)
    }
    // Once on checking it stays there until a card is named.
    val onChecking = data.copy(schedule = listOf(bill.copy(account = null)))
    assertEquals(listOf(BudgetWrite.UpdateBill(9, -5500, "12", PayPattern.MonthDays, null, null)), ops(onChecking).setBill("Phone plan", 5500, "monthly", listOf("12"), null, null).writes)
  }

  @Test
  fun an_account_is_removed_with_what_it_meant_for_bills_and_the_goal_and_undo_puts_it_back() {
    val checking = AccountRow("Made-up Checking", "Checking", 90000, "2026-11-01", position = 1, id = 1)
    val card = AccountRow("Made-up Card", "Card", 40000, "2026-11-01", limitCents = 200000, closeDay = 9, autopayDay = 20, position = 2, id = 2)
    val cushion = AccountRow("Made-up Cushion", "Cushion", 80000, "2026-11-01", position = 3, id = 3)
    val goal = mapOf("savings_goal_cents" to "50000", "savings_goal_set_on" to "2026-10-01", "savings_goal_start_cents" to "70000")
    val bills = listOf(ScheduleRow(9, "Streaming", -1500, "12", account = "Made-up Card"), ScheduleRow(10, "Gym", -3000, "3", account = "made-up card"), ScheduleRow(11, "Rent", -90000, "1"))
    val data = BudgetData(accounts = listOf(checking, card, cushion), schedule = bills, preferences = goal)

    // A card: only its row goes, and the bills charged to it are named, since they count against checking now.
    val gone = ops(data).removeAccount("made-up card")
    assertEquals("Removed Made-up Card. Its purchases stay. Streaming and Gym now count against checking.", gone.reply.text)
    assertEquals(listOf<BudgetWrite>(BudgetWrite.DeleteAccount("Made-up Card")), gone.writes)

    // Undo puts back the very row that went, limit and days and place included.
    val after = data.copy(accounts = listOf(checking, cushion))
    val back = gone.reply.undo!!.invoke(ops(after))!!
    assertEquals("Put Made-up Card back", back.reply.text)
    assertEquals(listOf<BudgetWrite>(BudgetWrite.RestoreAccount(card)), back.writes)
    assertEquals("There's already an account called Made-up Card.", gone.reply.undo!!.invoke(ops(data))!!.reply.text)

    // A cushion: the goal's start drops by what it held, so what's been saved toward the goal reads the same.
    val saved = ops(data).removeAccount("Made-up Cushion")
    assertEquals("Removed Made-up Cushion. Its purchases stay.", saved.reply.text)
    assertEquals(listOf(BudgetWrite.DeleteAccount("Made-up Cushion"), BudgetWrite.SetPreference("savings_goal_start_cents", "-10000")), saved.writes)
    val without = data.copy(accounts = listOf(checking, card), preferences = goal + ("savings_goal_start_cents" to "-10000"))
    assertEquals(
      listOf(BudgetWrite.RestoreAccount(cushion), BudgetWrite.SetPreference("savings_goal_start_cents", "70000")),
      saved.reply.undo!!.invoke(ops(without))!!.writes,
    )

    assertEquals(OpResult("Which account?", true), ops(data).removeAccount(" "))
    assertEquals(OpResult("There's no account called Elsewhere.", true), ops(data).removeAccount("Elsewhere"))
    assertEquals(OpResult("Which account: Made-up Checking, Made-up Card, Made-up Cushion?", true), ops(data).removeAccount("made-up"))
  }

  @Test
  fun an_account_the_pcs_bank_sync_counts_cant_be_taken_off_and_a_list_that_cant_be_read_stops_nothing() {
    val card = AccountRow("Made-up Card", "Card", 12000, "2026-11-01", id = 2)
    fun removed(linked: String?) =
      ops(BudgetData(accounts = listOf(card), preferences = linked?.let { mapOf("bank_linked_accounts" to it) }.orEmpty())).removeAccount("made-up card")

    val refused = removed("[\"made-up CARD\",\"Made-up Checking\"]")
    assertEquals(
      OpResult(
        "Made-up Card is linked through bank sync, so the next sync would add it again. " +
          "On the PC, under Settings, Budget, Change makes that bank account count as another one, and Remove takes the bank off.",
        true,
      ),
      refused,
    )

    // A PC on an older version sends no list, and one that's empty, not a list or holds something else names no account.
    for (linked in listOf(null, "", "[]", "not a list", "{\"names\":[\"Made-up Card\"]}", "[1,null,{\"name\":\"Made-up Card\"}]", "[\"Made-up Checking\"]")) {
      assertEquals("Removed Made-up Card. Its purchases stay.", removed(linked).reply.text, "$linked")
    }
  }

  // ---- Savings goal ----

  @Test
  fun a_savings_goal_needs_an_amount_and_a_date_after_today() {
    assertEquals(OpResult("How much do you want to save?", true), ops().setSavingsGoal(null, null))
    assertEquals(OpResult("How much do you want to save?", true), ops().setSavingsGoal(BudgetOps.MAX_GOAL_CENTS + 1, null))
    assertEquals(OpResult("What date do you want to reach it by? It needs to be after today.", true), ops().setSavingsGoal(50000, today))
  }

  @Test
  fun a_savings_goal_starts_from_what_is_saved_today_and_keeps_its_start_when_changed() {
    val savings = AccountRow("Made-up Savings", "Savings", 30000, "2026-11-01", id = 3)
    val result = ops(BudgetData(accounts = listOf(savings))).setSavingsGoal(50000, LocalDate(2027, 2, 1))

    assertEquals(
      listOf(
        BudgetWrite.SetPreference("savings_goal_cents", "50000"),
        BudgetWrite.SetPreference("savings_goal_by", "2027-02-01"),
        BudgetWrite.SetPreference("savings_goal_set_on", "2026-11-02"),
        BudgetWrite.SetPreference("savings_goal_start_cents", "30000"),
      ),
      result.writes,
    )
    assertTrue(result.reply.text.isNotEmpty() && !result.reply.text.startsWith("There's no savings goal"), result.reply.text)

    val set = BudgetData(accounts = listOf(savings), preferences = mapOf("savings_goal_cents" to "50000", "savings_goal_set_on" to "2026-10-01", "savings_goal_start_cents" to "10000"))
    val changed = ops(set).setSavingsGoal(80000, null)
    assertTrue(BudgetWrite.SetPreference("savings_goal_set_on", "2026-10-01") in changed.writes)
    assertTrue(BudgetWrite.SetPreference("savings_goal_start_cents", "10000") in changed.writes)
    assertTrue(BudgetWrite.SetPreference("savings_goal_by", "") in changed.writes)

    assertEquals("Removed your savings goal", ops(set).clearSavingsGoal().reply.text)
    assertEquals(4, ops(set).clearSavingsGoal().writes.size)
    assertEquals(OpResult("There's no savings goal to remove.", true), ops().clearSavingsGoal())
  }

  @Test
  fun a_savings_account_added_after_the_goal_starts_from_its_opening_balance() {
    val checking = AccountRow("Made-up Checking", "Checking", 90000, "2026-11-01", id = 1)
    val goal = mapOf("savings_goal_cents" to "50000", "savings_goal_set_on" to "2026-10-01", "savings_goal_start_cents" to "10000")
    val data = BudgetData(accounts = listOf(checking), preferences = goal)

    // The cushion already held $800 before it was written down here, so none of it was saved toward the goal.
    val added = ops(data).addAccount("Made-up Cushion", AccountKind.Cushion, 80000)
    assertEquals("Added Made-up Cushion at \$800.00", added.reply.text)
    assertEquals(BudgetWrite.SetPreference("savings_goal_start_cents", "90000"), added.writes.last())
    assertEquals(2, added.writes.size)

    // A card or checking account never moves the start, nor does setting an account that's already there.
    assertEquals(1, ops(data).addAccount("Made-up Card", AccountKind.Card, 40000).writes.size)
    assertEquals(1, ops(data).addAccount("made-up checking", AccountKind.Savings, 95000).writes.size)
    // With no goal there's nothing to move.
    assertEquals(1, ops(BudgetData(accounts = listOf(checking))).addAccount("Made-up Cushion", AccountKind.Cushion, 80000).writes.size)
  }

  // ---- Credit scores ----

  @Test
  fun a_credit_score_is_a_number_from_300_to_850_seen_on_or_before_today() {
    assertEquals(OpResult("What was the score? It's a number from 300 to 850.", true), ops().addCreditScore("seven", null, null, null))
    assertEquals(OpResult("What was the score? It's a number from 300 to 850.", true), ops().addCreditScore("900", null, null, null))
    assertEquals(OpResult("That date hasn't come yet. What day did you see the score?", true), ops().addCreditScore("720", null, today.plusDays(1), null))
  }

  @Test
  fun a_credit_score_says_how_it_moved_since_the_one_before() {
    val data = BudgetData(creditScores = listOf(CreditScoreRow(1, "2026-10-01", 700, addedAt = "x"), CreditScoreRow(2, "2026-12-01", 650, addedAt = "x")))

    val result = ops(data).addCreditScore(" 720 ", " a made-up app ", today, "  ")
    assertEquals("Logged a credit score of 720 from a made-up app on Nov 2, up 20 since Oct 1", result.reply.text)
    assertEquals(listOf(BudgetWrite.AddCreditScore(today, 720, "a made-up app", null, "2026-11-02T14:30:05.0000000-07:00")), result.writes)
    assertEquals("Logged a credit score of 690 on Nov 2, down 10 since Oct 1", ops(data).addCreditScore("690", null, null, null).reply.text)
    assertEquals("Logged a credit score of 700 on Nov 2", ops().addCreditScore("700", "", null, null).reply.text)
  }

  // ---- Questions ----

  @Test
  fun can_i_afford_this_answers_from_checking_and_asks_for_a_price() {
    assertEquals(OpReply("How much is it?", true), ops().checkAffordable(null, null))
    assertTrue(ops().checkAffordable(1000, null).text.startsWith("I don't have a checking balance yet."))

    val answer = ops(BudgetData(accounts = listOf(checking.copy(updatedOn = "2026-11-02")))).checkAffordable(5000, null)
    assertTrue(answer.isAnswer)
    assertTrue(answer.text.startsWith("Yes. Checking stays above your \$150.00 checking minimum.\n• If you buy it, checking would get as low as about \$350.00."), answer.text)
    assertTrue(answer.text.endsWith("\n\nNothing else is scheduled before then. I only know the bills and purchases that reached me."), answer.text)

    val tight = ops(BudgetData(accounts = listOf(checking.copy(updatedOn = "2026-11-02")))).checkAffordable(30000, null)
    assertTrue(tight.text.startsWith("No, not comfortably. Checking would go \$50.00 under your \$150.00 checking minimum."), tight.text)
  }

  @Test
  fun on_a_card_it_says_what_the_charge_does_to_the_limit() {
    val data = BudgetData(accounts = listOf(checking.copy(updatedOn = "2026-11-02"), card.copy(updatedOn = "2026-11-02")))

    val text = ops(data).checkAffordable(30000, "card").text
    assertTrue(text.contains("On Made-up Card that's 42% of its limit when it closes Nov 20, up from 12%. Paying \$120.00 before then keeps it at 30%."), text)
  }

  @Test
  fun look_for_patterns_names_small_purchases_that_add_up() {
    val small = (1..8).map { ExpenseRow(it.toLong(), "Made up cafe", today.minusDays(it.toLong()).toString(), 500, "Food", createdAt = "${today}T08:00:00") }
    val lines = ops(BudgetData(expenses = small, categories = listOf(food))).spendingPatterns()

    assertEquals("8 purchases under \$10.00 in the last 30 days added up to \$40.00.", lines.first())
    assertEquals("Card and bank imports only carry dates, so time of day comes from typed purchases alone.", lines.last())
    assertEquals("Nothing stands out in the last 30 days.", ops().spendingPatterns().first())
  }

  // ---- Forms ----

  @Test
  fun a_money_box_reads_dollars_and_cents() {
    assertEquals(125050L, BudgetOps.parseCents("$1,250.50"))
    assertEquals(1200L, BudgetOps.parseCents(" 12 "))
    assertEquals(1250L, BudgetOps.parseCents("12.5"))
    assertEquals(50L, BudgetOps.parseCents(".5"))
    assertEquals(1L, BudgetOps.parseCents("0.005"))
    assertNull(BudgetOps.parseCents(""))
    assertNull(BudgetOps.parseCents("-3"))
    assertNull(BudgetOps.parseCents("twelve"))
    assertNull(BudgetOps.parseCents("1.2.3"))
  }

  @Test
  fun a_huge_amount_in_a_money_box_is_not_an_amount() {
    // Seventeen digits or more would overflow cents; anything over a trillion dollars is turned away.
    assertNull(BudgetOps.parseCents("12345678901234567"))
    assertNull(BudgetOps.parseCents("99999999999999999999999.99"))
    assertNull(BudgetOps.parseCents("1,000,000,000,000.01"))
    assertEquals(100_000_000_000_000L, BudgetOps.parseCents("1,000,000,000,000"))
  }

  // ---- Other pages ----

  @Test
  fun to_do_shows_safe_to_spend_only_while_there_is_some_left() {
    val budget = mapOf("monthly_budget_cents" to "290000")
    assertNull(BudgetLinks.safeToSpendLine(BudgetData(), today, zone))
    assertEquals("Safe to spend today: \$100.00", BudgetLinks.safeToSpendLine(BudgetData(preferences = budget), LocalDate(2026, 11, 2), zone))
    val spent = BudgetData(preferences = budget, expenses = listOf(purchase(1, "Made up market", 290000)))
    assertNull(BudgetLinks.safeToSpendLine(spent, today, zone))
  }

  @Test
  fun find_lists_a_purchase_by_its_merchant_with_its_day_and_amount_and_knows_where_it_is() {
    val data = BudgetData(expenses = listOf(purchase(5, "CORNER MART OAKHAVEN ZZ", 1899, category = "")))

    val found = BudgetLinks.find(data, "corner", today, 6, zone).single()
    assertEquals(FoundPage.Budget, found.page)
    assertEquals("Corner Mart", found.title)
    assertEquals("Budget, Nov 2, \$18.99", found.where)
    assertEquals(FoundTarget.Purchase(5), found.target)
    assertEquals(PurchasePlace(LocalDate(2026, 11, 1), BudgetMath.UNCATEGORIZED_LABEL), BudgetLinks.place(data, 5, zone))
    assertNull(BudgetLinks.place(data, 6, zone))
  }
}
