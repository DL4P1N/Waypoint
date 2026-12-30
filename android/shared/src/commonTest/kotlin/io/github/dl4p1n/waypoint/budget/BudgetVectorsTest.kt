package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.RoundingMode
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Runs every case in shared/budget/vectors.json, the cases the PC's BudgetPage.Read runs too
 * (tests/Waypoint.Core.Tests/Budget/BudgetVectorsTests.cs), so both apps read the same rows into the same Budget page.
 * The file sits at the repo root, outside android/, and is read from there.
 */
class BudgetVectorsTest {
  /** Any zone gives the same page: the PC test writes moments in its own zone, and this one in this zone. */
  private val zone = TimeZone.of("America/Denver")

  @Test
  fun every_shared_case_reads_as_expected() {
    val root = Json.parseToJsonElement(RepoFiles.text("shared/budget/vectors.json")).jsonObject
    val cases = root.getValue("cases").jsonArray
    assertTrue(cases.size >= 8, "The shared file should hold at least 8 cases, has ${cases.size}")

    val failures = mutableListOf<String>()
    for (case in cases.map { it.jsonObject }) {
      val name = case.string("name")!!
      val expected = case.getValue("expected").jsonObject
      val actual = run(case)
      for ((key, value) in actual) {
        if (expected[key] != value) failures += "$name.$key:\n  expected ${expected[key]}\n  actual   $value"
      }
      val missing = expected.keys - actual.keys
      if (missing.isNotEmpty()) failures += "$name: not checked here: $missing"
    }
    if (failures.isNotEmpty()) fail("${failures.size} differences:\n" + failures.joinToString("\n"))
  }

  /** A case with profiles is read with the bank profiles the PC would send; one without, as a phone it hasn't sent any to. */
  private fun run(case: JsonObject): JsonObject {
    val profiles = case.string("profiles")?.let { BankProfiles.parse(it) ?: error("${case.string("name")}: its profiles can't be read") } ?: BankProfiles.NONE
    return BankProfiles.use(profiles) { read(case) }
  }

  private fun read(case: JsonObject): JsonObject {
    var data = data(case.getValue("tables").jsonObject)
    val today = LocalDate.parse(case.string("today")!!)
    var undo: (BudgetOps.() -> OpResult?)? = null
    val replies = case["steps"]?.jsonArray.orEmpty().map { step ->
      val at = step.jsonObject.string("at")?.split(":")?.map { it.toInt() } ?: listOf(12, 0)
      val ops = BudgetOps(data, today, today.atTime(at[0], at[1]), zone)
      val result = if (step.jsonObject.string("do") == "undo") undo!!(ops)!! else run(ops, step.jsonObject, today)
      result.reply.undo?.let { undo = it }
      data = apply(data, result.writes)
      JsonPrimitive(result.reply.text)
    }
    val month = LocalDate.parse(case.string("month")!!)
    val page = BudgetPage.read(data, month, today, zone)
    val searches = JsonArray(case.getValue("searches").jsonArray.map { query ->
      val words = query.jsonPrimitive.content
      JsonObject(mapOf("query" to JsonPrimitive(words), "rows" to rows(PurchaseSearch.search(data, words, today, 50, zone))))
    })
    val described = describe(page, searches)
    return if (replies.isEmpty()) described else JsonObject(described + ("replies" to JsonArray(replies)))
  }

  /** One change made from the Budget page before it's read, as the PC test's Do makes it. */
  private fun run(ops: BudgetOps, step: JsonObject, today: LocalDate): OpResult = when (val kind = step.string("do")) {
    "balance" -> ops.setBalance(step.string("account")!!, step.long("cents")!!)
    "limit" -> ops.setCardLimit(step.string("card"), step.long("cents"), step.string("close"), step.string("autopay"))
    "bill" -> ops.setBill(step.string("name"), step.long("cents"), null, listOf(step.string("day")!!), null, step.string("account"))
    "paid" -> ops.confirmPayTyped(step.long("cents"))
    "afford" -> OpResult(ops.checkAffordable(step.long("cents"), step.string("card")))
    "categorize" -> ops.categorizePurchase(step.long("id")!!, step.string("category")!!)
    "categorize_every" -> ops.categorizeMerchant(step.long("id")!!, step.string("category")!!)
    "remove_account" -> ops.removeAccount(step.string("name"))
    "expense" -> ops.addExpense(step.string("title")!!, step.long("cents"), null, today)
    else -> error("No step called $kind")
  }

  /** The rows after a step's writes, stored as BudgetStore stores them. */
  private fun apply(data: BudgetData, writes: List<BudgetWrite>): BudgetData = writes.fold(data) { rows, write ->
    when (write) {
      is BudgetWrite.SaveAccount -> rows.copy(accounts = rows.accounts.map { if (it.name == write.account.name) write.account else it })
      is BudgetWrite.DeleteAccount -> rows.copy(accounts = rows.accounts.filter { it.name != write.name })
      is BudgetWrite.SetPreference -> rows.copy(preferences = rows.preferences + (write.key to write.value))
      is BudgetWrite.AddSchedule -> rows.copy(schedule = rows.schedule + write.row.copy(id = (rows.schedule.maxOfOrNull { it.id } ?: 0) + 1))
      is BudgetWrite.UpdateBill -> rows.copy(
        schedule = rows.schedule.map {
          if (it.id == write.id) it.copy(amountCents = write.amountCents, days = write.days, pattern = write.pattern.name, anchor = write.anchor?.toString(), account = write.account) else it
        }
      )
      is BudgetWrite.AddExpense -> rows.copy(
        expenses = rows.expenses + ExpenseRow(id = rows.expenses.maxOf { it.id } + 1, title = write.title, dueDate = write.dueDate.toString(), amountCents = write.amountCents, category = write.category, createdAt = write.createdAt, uid = "new")
      )
      is BudgetWrite.SetExpenseCategory -> rows.copy(expenses = rows.expenses.map { if (it.id == write.id) it.copy(category = write.category) else it })
      is BudgetWrite.CategorizeMatching -> rows.copy(expenses = rows.expenses.map { if (write.covers(it.title)) it.copy(category = write.category) else it })
      is BudgetWrite.SaveMerchantRule -> rows.copy(merchantRules = rows.merchantRules.filter { it.match != write.match } + MerchantRuleRow(write.match, write.category))
      is BudgetWrite.DeleteMerchantRule -> rows.copy(merchantRules = rows.merchantRules.filter { it.match != write.match })
      is BudgetWrite.AddCheckingActivity -> rows.copy(checkingActivity = rows.checkingActivity + write.row)
      is BudgetWrite.RecordDeposit -> rows.copy(payDeposits = rows.payDeposits + write.row)
      else -> fail("These steps don't write $write")
    }
  }

  /** What both apps compare, in the shape the vectors keep it. */
  private fun describe(page: BudgetPage, searches: JsonArray): JsonObject = obj(
    "safe_to_spend" to page.safeToSpend,
    "safe_to_spend_reason" to page.safeToSpendReason,
    "hero_note" to page.heroNote,
    "left_this_week" to BudgetReport.leftThisWeek(page.thisMonth),
    "left_this_month" to BudgetReport.leftThisMonth(page.thisMonth),
    "categories" to JsonArray(page.categories.map { arr(it.name, it.monthlyCents, it.period.name) }),
    "month" to details(page.month),
    "this_month" to details(page.thisMonth),
    "report" to sections(page.report),
    "attention" to JsonArray(BudgetReport.attention(page.report).map { JsonPrimitive(BudgetReport.shortAttention(it)) }),
    "review" to section(page.review),
    "top_merchants" to section(BudgetReport.topMerchants(page.month)),
    "outcomes" to section(page.outcomes!!),
    "tip" to page.tip,
    "pay_line" to page.payLine,
    "pay_form" to page.payForm?.let { form ->
      obj(
        "pattern" to form.pattern,
        "days" to JsonArray(form.days.map { JsonPrimitive(it) }),
        "next" to form.next?.toString(),
        "cents" to form.cents,
        "hourly_rate" to form.hourlyRate?.setScale(2, RoundingMode.HALF_UP)?.toPlainString(),
        "calendar_through" to form.calendarThrough?.toString(),
      )
    },
    "current_accounts" to JsonArray(page.currentAccounts.map { arr(it.name, it.kind.name, it.balanceCents) }),
    "cards_at_month_end" to JsonArray(page.cardsAtMonthEnd.map { arr(it.label, it.value) }),
    "stale_balances" to page.staleBalances,
    "goal" to page.goal?.let { goal ->
      obj(
        "saved_cents" to goal.savedCents,
        "set_aside_cents" to goal.setAsideCents,
        "per_paycheck_cents" to goal.perPaycheckCents,
        "per_month_cents" to goal.perMonthCents,
        "next_payday" to goal.nextPayday?.toString(),
        "has_savings_account" to goal.hasSavingsAccount,
      )
    },
    "goal_line" to page.goalLine,
    "summary" to sections(page.summary),
    "trend" to JsonArray(page.trend.map { arr(it.day.toString(), it.assetsCents, it.owedCents) }),
    "trend_months" to section(page.trendMonths),
    "credit_scores" to section(page.creditScores),
    "bills" to JsonArray(page.bills.map { JsonPrimitive(it) }),
    "bills_line" to page.billsLine,
    "wait_list" to JsonArray(page.waitList.map { JsonPrimitive(it.description) }),
    "default_wait_hours" to page.defaultWaitHours,
    "searches" to searches,
  )

  private fun details(details: List<CategoryDetail>): JsonArray = JsonArray(details.map {
    obj("name" to it.name, "cap" to it.capCents, "month_cents" to it.monthCents, "week_cap" to it.weekCapCents, "week_cents" to it.weekCents, "period" to it.period.name, "rows" to rows(it.rows))
  })

  private fun rows(rows: List<SpendingRow>): JsonArray = JsonArray(rows.map {
    arr(it.date.toString(), it.title, it.amountCents, it.category, it.oneOff, it.reimbursedCents, it.source, it.at?.let { at -> listOf(at.hour, at.minute, at.second).joinToString(":") { part -> part.toString().padStart(2, '0') } })
  })

  private fun sections(sections: List<ReportSection>): JsonArray = JsonArray(sections.map(::section))

  private fun section(section: ReportSection): JsonObject =
    obj("title" to section.title, "rows" to JsonArray(section.rows.map { arr(it.label, it.value, it.flagged, it.note) }))

  private fun element(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    else -> error("Unexpected $value")
  }

  private fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { it.first to element(it.second) })

  private fun arr(vararg values: Any?): JsonArray = JsonArray(values.map(::element))

  // ---- The rows, as the phone keeps them ----

  internal fun data(tables: JsonObject): BudgetData {
    val known = setOf(
      "items", "budget_categories", "budget_accounts", "wait_list", "other_income", "checking_activity", "card_payments", "budget_schedule",
      "pay_calendar", "pay_deposits", "credit_scores", "net_worth_snapshots", "brokerage_deposits", "import_matches", "work_hours", "work_dates", "preferences", "merchant_rules",
      "repayments", "repayment_shares",
    )
    val unknown = tables.keys - known
    assertTrue(unknown.isEmpty(), "Tables the phone test doesn't read: $unknown")

    fun rows(table: String): List<JsonObject> = tables[table]?.jsonArray?.map { it.jsonObject }.orEmpty()
    val items = rows("items")
    return BudgetData(
      expenses = items.filter { it.string("kind") == "Expense" }.map {
        ExpenseRow(
          id = it.long("id")!!,
          title = it.string("title")!!,
          dueDate = it.string("due_date"),
          amountCents = it.long("amount_cents"),
          category = it.string("category"),
          oneOff = it.flag("one_off"),
          reimbursedCents = it.long("reimbursed_cents") ?: 0,
          importKey = it.string("import_key"),
          account = it.string("account"),
          createdAt = it.string("created_at")!!,
          canceled = it.flag("canceled"),
          uid = "item-${it.long("id")}",
        )
      },
      // As BudgetStore reads them: open, not deleted, and of the kinds that go on To do.
      openItems = items.filter { it.string("kind") in BudgetBook.OPEN_KINDS && !it.flag("done") && !it.flag("canceled") }.map {
        OpenItemRow(it.long("id")!!, it.string("title")!!, it.string("kind")!!, it.string("due_date"), it.long("amount_cents"), it.string("recurrence"), it.string("due_time"), it.string("usual_date"))
      },
      firstUsedOn = items.mapNotNull { it.string("created_at")?.take(10) }.minOrNull(),
      merchantRules = rows("merchant_rules").map { MerchantRuleRow(it.string("match")!!, it.string("category")!!) },
      categories = rows("budget_categories").map { CategoryRow(it.string("name")!!, it.long("monthly_cents"), it.string("period") ?: "Month", (it.long("position") ?: 0).toInt()) },
      accounts = rows("budget_accounts").map {
        AccountRow(
          name = it.string("name")!!,
          kind = it.string("kind")!!,
          balanceCents = it.long("balance_cents")!!,
          updatedOn = it.string("updated_on")!!,
          limitCents = it.long("limit_cents"),
          closeDay = it.long("close_day")?.toInt(),
          autopayDay = it.long("autopay_day")?.toInt(),
          alertCents = it.long("alert_cents"),
          // The PC keeps the moment with its offset, so it's written that way here, in this test's zone, as the
          // phone writes it too.
          setAt = it.string("set_at")?.let { wall -> roundTripMoment(LocalDateTime.parse(wall), zone) },
          position = (it.long("position") ?: 0).toInt(),
        )
      },
      waitList = rows("wait_list").map {
        WaitRow(it.long("id")!!, it.string("description")!!, it.long("price_cents")!!, it.string("added_at")!!, (it.long("hours") ?: 48).toInt(), it.string("reason"), it.string("decision"))
      },
      otherIncome = rows("other_income").map { OtherIncomeRow(it.long("id")!!, it.string("received_on")!!, it.string("source")!!, it.long("amount_cents")!!) },
      checkingActivity = rows("checking_activity").mapIndexed { index, it ->
        CheckingActivityRow(it.string("import_key")!!, it.string("posted_on")!!, it.string("description")!!, it.long("cents")!!, index + 1L)
      },
      cardPayments = rows("card_payments").mapIndexed { index, it ->
        CardPaymentRow(it.string("import_key")!!, it.string("account")!!, it.string("paid_on")!!, it.long("cents")!!, index + 1L)
      },
      schedule = rows("budget_schedule").map {
        ScheduleRow(
          it.long("id")!!, it.string("label")!!, it.long("amount_cents")!!, it.string("days")!!, it.flag("earlier_on_weekend"),
          it.string("pattern") ?: "MonthDays", it.string("anchor"), it.string("account"), it.string("added_on"),
        )
      },
      payCalendar = rows("pay_calendar").map { PayCalendarRow(it.long("schedule_id")!!, it.string("pay_on")!!) },
      payDeposits = rows("pay_deposits").map { PayDepositRow(it.string("label")!!, it.string("due_on")!!, it.string("received_on")!!, it.long("cents")!!, it.string("typed_key")) },
      creditScores = rows("credit_scores").map {
        CreditScoreRow(it.long("id")!!, it.string("on_date")!!, it.getValue("score").jsonPrimitive.int, it.string("source"), it.string("note"), it.string("added_at")!!)
      },
      netWorthSnapshots = rows("net_worth_snapshots").map { NetWorthSnapshotRow(it.string("day")!!, it.long("assets_cents")!!, it.long("owed_cents")!!, it.string("parts")!!) },
      brokerageDeposits = rows("brokerage_deposits").map { BrokerageDepositRow(it.long("id")!!, it.string("received_on")!!, it.long("cents")!!) },
      importMatches = rows("import_matches").map { ImportMatchRow(it.string("import_key")!!, "item-${it.long("item_id")}", it.flag("typed"), it.flag("backfilled")) },
      repayments = rows("repayments").mapIndexed { index, it ->
        RepaymentRow(
          it.string("message_id")!!, it.string("payer")!!, it.long("cents")!!, it.string("note"), it.string("received_on")!!, it.string("status") ?: PaymentAppAnswers.WAITING,
          it.string("rest"), it.long("id") ?: (index + 1L), it.string("same_money"), it.string("answer_id"), it.string("also_key"),
        )
      },
      repaymentShares = rows("repayment_shares").mapIndexed { index, it ->
        RepaymentShareRow(it.string("repayment_key")!!, "item-${it.long("item_id")}", it.long("cents")!!, it.long("id") ?: (index + 1L), it.string("answer_id"))
      },
      workHours = rows("work_hours").map { WorkHourRow(it.string("day")!!, it.string("start_time")!!, it.string("end_time")!!) },
      workDates = rows("work_dates").map { WorkDateRow(it.string("work_date")!!, it.string("start_time"), it.string("end_time")) },
      preferences = tables["preferences"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
    )
  }

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

  private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

  private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.longOrNull == 1L) } ?: false

}
