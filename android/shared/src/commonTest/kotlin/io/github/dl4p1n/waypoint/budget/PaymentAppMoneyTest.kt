package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Payment app money, with the PC's words and checks (PaymentAppMoney.cs, WaypointDatabase.PaymentApp.cs and
 * PaymentAppTests.cs), on made-up data: what each payment asks, shares and the rest, income, moved, Change, the
 * purchases offered, and a purchase's repaid part worked out from the shares. The shared cases in
 * shared/budget/payment-app-vectors.json, which the PC runs too, are run here as well.
 */
class PaymentAppMoneyTest {
  private val zone = TimeZone.of("America/Denver")
  private val today = LocalDate(2026, 12, 8)
  private val now = today.atTime(12, 0)

  private fun purchase(id: Long, title: String, cents: Long, daysBack: Long, reimbursed: Long = 0, oneOff: Boolean = false, canceled: Boolean = false) =
    ExpenseRow(id, title, today.minusDays(daysBack).toString(), cents, "Meals out", oneOff, reimbursed, createdAt = "${today.minusDays(daysBack)}T12:00:00", canceled = canceled, uid = "item-$id")

  private fun money(
    key: String, payer: String, cents: Long, note: String? = null, daysBack: Long = 0, status: String = PaymentAppAnswers.WAITING, rest: String? = null, id: Long = 1,
    answerId: String? = null,
  ) = RepaymentRow(key, payer, cents, note, today.minusDays(daysBack).toString(), status, rest, id, key, answerId)

  private val purchases = listOf(
    purchase(1, "BLUE PLATE DINER #12", 3000, 3),
    purchase(2, "Made up market", 2500, 2),
    purchase(3, "Made up cinema", 1200, 1),
  )

  private fun ops(data: BudgetData) = BudgetOps(data, today, now, zone) { ANSWER }

  private fun book(data: BudgetData) = BudgetBook(data, zone, null)

  // ---- Words ----

  @Test
  fun each_payment_asks_what_it_was_with_who_sent_it_and_their_note() {
    val tacos = PaymentAppRepayment("app|1", "Alex Rivera", 4000, "tacos and groceries", LocalDate(2026, 12, 7))
    assertEquals("\$40.00 came in from Alex Rivera for tacos and groceries on Dec 7. What was it?", PaymentAppAnswers.question(tacos))
    assertEquals("\$40.00 came in from Tailspin Pay on Dec 7. What was it?", PaymentAppAnswers.question(tacos.copy(payer = "Tailspin Pay", note = null)))
    assertEquals(PaymentAppAnswers.question(tacos), PaymentAppAnswers.ask(tacos))

    val part = tacos.copy(answer = PaymentAppAnswers.PAID_BACK, shares = listOf(RepaymentShare(1, "BLUE PLATE DINER #12", 3000)))
    assertTrue(part.isWaiting)
    assertEquals("\$30.00 of Alex Rivera's \$40.00 paid back Blue Plate Diner. \$10.00 is left. What was the rest?", PaymentAppAnswers.ask(part))
    assertEquals("\$40.00 from Alex Rivera, Dec 7: paid back Blue Plate Diner, and \$10.00 was money earned or given", PaymentAppAnswers.answered(part.copy(rest = PaymentAppAnswers.INCOME)))
    assertEquals("\$40.00 from Alex Rivera, Dec 7: money earned or given", PaymentAppAnswers.answered(tacos.copy(answer = PaymentAppAnswers.INCOME)))
    assertEquals("\$40.00 from Alex Rivera, Dec 7: my own money moved", PaymentAppAnswers.answered(tacos.copy(answer = PaymentAppAnswers.MOVED)))
  }

  @Test
  fun names_are_joined_the_way_they_are_said() {
    fun share(title: String?) = RepaymentShare(1, title, 100)
    assertEquals("nothing", PaymentAppAnswers.titles(emptyList()))
    assertEquals("a purchase", PaymentAppAnswers.titles(listOf(share(null))))
    assertEquals("A and B", PaymentAppAnswers.titles(listOf(share("A"), share("B"))))
    assertEquals("A, B and C", PaymentAppAnswers.titles(listOf(share("A"), share("B"), share("C"))))
  }

  @Test
  fun the_usual_split_fills_each_purchase_in_the_order_picked_until_the_money_runs_out() {
    assertEquals(listOf(1L to 3000L, 2L to 1000L), PaymentAppAnswers.split(4000, listOf(1L to 3000L, 2L to 2500L, 3L to 1200L)))
    assertEquals(listOf(2L to 2500L, 1L to 1500L), PaymentAppAnswers.split(4000, listOf(2L to 2500L, 1L to 3000L)))
    assertEquals(listOf(1L to 500L), PaymentAppAnswers.split(500, listOf(4L to -100L, 1L to 3000L)))
  }

  // ---- Answers ----

  @Test
  fun shares_need_a_purchase_fit_the_payment_and_the_rest_said() {
    val data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    assertEquals(OpResult("Pick at least one purchase, with a share above \$0.00.", true), ops(data).sharePayment("app|1", listOf(1L to 0L), null))
    assertEquals(OpResult("The shares come to more than \$40.00. Make them add up to that or less.", true), ops(data).sharePayment("app|1", listOf(1L to 3000L, 2L to 2000L), null))
    assertEquals(OpResult("That's more than is left to pay back on Made up cinema (\$12.00).", true), ops(data).sharePayment("app|1", listOf(3L to 1300L), PaymentAppAnswers.MOVED))
    assertEquals(OpResult(PaymentAppAnswers.SAY_THE_REST, true), ops(data).sharePayment("app|1", listOf(1L to 3000L), null))
    assertEquals(OpResult("Couldn't find that purchase"), ops(data).sharePayment("app|1", listOf(9L to 100L), PaymentAppAnswers.MOVED))
    assertEquals(OpResult(PaymentAppAnswers.ALREADY_ANSWERED), ops(data).sharePayment("app|9", listOf(1L to 100L), null))
  }

  @Test
  fun shares_with_the_rest_as_income_take_the_purchase_off_and_count_the_rest() {
    var data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000, "tacos")))
    val result = ops(data).sharePayment("app|1", listOf(1L to 2000L, 2L to 500L, 1L to 1000L), PaymentAppAnswers.INCOME)
    assertEquals("Marked \$35.00 from Alex Rivera repaid on Blue Plate Diner and Made up market. The other \$5.00 counts as income", result.reply.text)
    assertEquals(
      listOf(
        BudgetWrite.AddRepaymentShare("app|1", "item-1", 3000, ANSWER),
        BudgetWrite.AddRepaymentShare("app|1", "item-2", 500, ANSWER),
        BudgetWrite.SetRepaymentAnswer("app|1", PaymentAppAnswers.PAID_BACK, PaymentAppAnswers.INCOME, ANSWER),
      ),
      result.writes,
    )
    data = PaymentAppWrites.apply(data, result.writes)

    val spending = book(data).spending(today.minusDays(5), today)
    assertEquals(3000L, spending.single { it.id == 1L }.reimbursedCents)
    assertEquals(500L, spending.single { it.id == 2L }.reimbursedCents)
    assertEquals(listOf(OtherIncome(today, "Alex Rivera", 500)), book(data).otherIncomeFor(today.year))
    assertTrue(book(data).waitingRepayments().isEmpty())
    assertEquals(listOf("\$40.00 from Alex Rivera, Dec 8: paid back Blue Plate Diner and Made up market, and \$5.00 was money earned or given"), book(data).answeredRepayments(today).map(PaymentAppAnswers::answered))
  }

  @Test
  fun a_partly_paid_back_payment_waits_and_its_rest_is_answered_later() {
    var data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    val picked = ops(data).matchRepaymentTo("app|1", 3)
    assertEquals("Marked \$12.00 from Alex Rivera repaid on Made up cinema. \$28.00 is left. What was the rest?", picked.reply.text)
    data = PaymentAppWrites.apply(data, picked.writes)
    assertEquals(listOf("app|1"), book(data).waitingRepayments().map { it.key })

    val moved = ops(data).clearRepayment("app|1")
    assertEquals("Marked \$12.00 from Alex Rivera repaid on Made up cinema. The other \$28.00 won't count in your budget", moved.reply.text)
    // Answering the rest keeps the answer's ID, so its share still counts.
    assertEquals(listOf(BudgetWrite.SetRepaymentAnswer("app|1", PaymentAppAnswers.PAID_BACK, PaymentAppAnswers.MOVED, ANSWER)), moved.writes)
    data = PaymentAppWrites.apply(data, moved.writes)
    assertTrue(book(data).otherIncomeFor(today.year).isEmpty())
    assertEquals(OpResult(PaymentAppAnswers.ALREADY_ANSWERED), ops(data).countRepaymentAsIncome("app|1"))
  }

  @Test
  fun income_and_moved_answer_the_whole_payment() {
    val data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000), money("app|2", "Sam Lee", 1500, id = 2)))
    val income = ops(data).countRepaymentAsIncome("app|1")
    assertEquals("\$40.00 from Alex Rivera counts as income", income.reply.text)
    assertEquals(listOf(BudgetWrite.SetRepaymentAnswer("app|1", PaymentAppAnswers.INCOME, null, null)), income.writes)
    val after = PaymentAppWrites.apply(data, income.writes)
    assertEquals(listOf(OtherIncome(today, "Alex Rivera", 4000)), book(after).otherIncomeFor(today.year))

    assertEquals("\$15.00 from Sam Lee won't count in your budget", ops(data).clearRepayment("app|2").reply.text)
  }

  @Test
  fun change_asks_again_and_takes_every_share_back_off_its_purchase() {
    var data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    data = PaymentAppWrites.apply(data, ops(data).sharePayment("app|1", listOf(2L to 2500L, 3L to 1200L), PaymentAppAnswers.MOVED).writes)
    assertEquals(2500L, book(data).spending(today.minusDays(5), today).single { it.id == 2L }.reimbursedCents)

    val reopen = ops(data).reopenRepayment("app|1")
    assertEquals("Asking again about \$40.00 from Alex Rivera", reopen.reply.text)
    data = PaymentAppWrites.apply(data, reopen.writes)
    assertTrue(data.repaymentShares.isEmpty())
    assertEquals(0L, book(data).spending(today.minusDays(5), today).single { it.id == 2L }.reimbursedCents)
    assertEquals(listOf("app|1"), book(data).waitingRepayments().map { it.key })
    assertEquals(OpResult(PaymentAppAnswers.ALREADY_WAITING), ops(data).reopenRepayment("app|1"))
  }

  @Test
  fun a_purchase_is_never_repaid_past_what_it_cost() {
    val data = BudgetData(
      expenses = listOf(purchase(1, "Made up market", 2500, 1, reimbursed = 1000)),
      repayments = listOf(money("app|1", "Alex Rivera", 4000, status = PaymentAppAnswers.PAID_BACK, rest = PaymentAppAnswers.MOVED, answerId = ANSWER)),
      repaymentShares = listOf(RepaymentShareRow("app|1", "item-1", 4000, 1, ANSWER)),
    )
    assertEquals(2500L, book(data).repaid(data.expenses.single()))
    // A share whose payment was taken back doesn't count.
    val waiting = data.copy(repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    assertEquals(1000L, book(waiting).repaid(waiting.expenses.single()))
  }

  // ---- Answer IDs ----

  @Test
  fun only_shares_of_the_payments_current_answer_count_and_null_never_does() {
    val data = BudgetData(
      expenses = purchases,
      repayments = listOf(
        money("app|1", "Alex Rivera", 4000, status = PaymentAppAnswers.PAID_BACK, rest = PaymentAppAnswers.INCOME, answerId = "made-up-pc"),
        money("app|2", "Sam Lee", 1200, status = PaymentAppAnswers.PAID_BACK, rest = PaymentAppAnswers.INCOME, id = 2),
      ),
      repaymentShares = listOf(
        // The phone's answer from before the sync, which the PC's newer answer replaced.
        RepaymentShareRow("app|1", "item-1", 3000, 1, "made-up-phone"),
        RepaymentShareRow("app|1", "item-1", 1000, 2, "made-up-pc"),
        RepaymentShareRow("app|1", "item-2", 500, 3, "made-up-pc"),
        // Neither the payment nor its share has an ID, so it never counts.
        RepaymentShareRow("app|2", "item-3", 1200, 4, null),
      ),
    )
    val book = book(data)
    assertEquals(listOf(1000L, 500L, 0L), data.expenses.map(book::repaid))
    assertEquals(listOf(OtherIncome(today, "Alex Rivera", 2500), OtherIncome(today, "Sam Lee", 1200)), book.otherIncomeFor(today.year))
    assertEquals(listOf(1000L, 500L), book.repayment("app|1")!!.shares.map { it.cents })
    assertEquals("\$40.00 from Alex Rivera, Dec 8: paid back Blue Plate Diner and Made up market, and \$25.00 was money earned or given", PaymentAppAnswers.answered(book.repayment("app|1")!!))

    // Change takes back the payment's shares by its key and by its answer, the other device's too.
    val reopen = ops(data).reopenRepayment("app|1")
    assertEquals(listOf(BudgetWrite.DeleteRepaymentShares("app|1", "made-up-pc"), BudgetWrite.SetRepaymentAnswer("app|1", PaymentAppAnswers.WAITING, null, null)), reopen.writes)
    val after = PaymentAppWrites.apply(data, reopen.writes)
    assertEquals(listOf(4L), after.repaymentShares.map { it.id })
    assertNull(after.repayments.first().answerId)
  }

  @Test
  fun a_new_answer_gets_a_new_id_and_more_shares_for_a_part_keep_it() {
    var data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    var made = 0
    fun ops() = BudgetOps(data, today, now, zone) { "made-up-${++made}" }
    data = PaymentAppWrites.apply(data, ops().matchRepaymentTo("app|1", 3).writes)
    assertEquals("made-up-1", data.repayments.single().answerId)
    data = PaymentAppWrites.apply(data, ops().matchRepaymentTo("app|1", 2).writes)
    assertEquals("made-up-1", data.repayments.single().answerId)
    assertEquals(listOf("made-up-1", "made-up-1"), data.repaymentShares.map { it.answerId })
    assertEquals(1, made)

    // Taken back and answered again, it's a new answer.
    data = PaymentAppWrites.apply(data, ops().reopenRepayment("app|1").writes)
    data = PaymentAppWrites.apply(data, ops().sharePayment("app|1", listOf(1L to 3000L), PaymentAppAnswers.MOVED).writes)
    assertEquals("made-up-2", data.repayments.single().answerId)
    // Income for a whole payment has no ID.
    data = PaymentAppWrites.apply(data, ops().reopenRepayment("app|1").writes)
    data = PaymentAppWrites.apply(data, ops().countRepaymentAsIncome("app|1").writes)
    assertNull(data.repayments.single().answerId)
    assertTrue(data.repaymentShares.isEmpty())
  }

  // ---- Kept on the purchase from before ----

  @Test
  fun one_kept_on_its_purchase_from_before_counts_only_there_and_cant_be_changed() {
    val data = BudgetData(
      expenses = listOf(purchase(1, "Made up market", 2500, 1, reimbursed = 2000)),
      repayments = listOf(money("made-up-email-1", "Sam Lee", 2000, status = PaymentAppAnswers.SETTLED)),
    )
    val book = book(data)
    assertEquals(2000L, book.repaid(data.expenses.single()))
    assertTrue(book.waitingRepayments().isEmpty())
    assertTrue(book.otherIncomeFor(today.year).isEmpty())
    val money = book.answeredRepayments(today).single()
    assertEquals("\$20.00 from Sam Lee, Dec 8: paid back a purchase (kept on the purchase from before)", PaymentAppAnswers.answered(money))
    assertFalse(PaymentAppAnswers.canChange(money))
    assertTrue(PaymentAppAnswers.canChange(money.copy(answer = PaymentAppAnswers.INCOME)))
    assertEquals(OpResult(PaymentAppAnswers.SETTLED_BEFORE), ops(data).reopenRepayment("made-up-email-1"))
    assertEquals(OpResult(PaymentAppAnswers.ALREADY_ANSWERED), ops(data).countRepaymentAsIncome("made-up-email-1"))
  }

  // ---- Purchases offered ----

  @Test
  fun the_purchases_offered_are_recent_unrepaid_ones_that_fit_first_then_newest() {
    val data = BudgetData(
      expenses = purchases + listOf(
        purchase(4, "Made up bakery", 900, 30),
        purchase(5, "Made up deli", 1500, 1, oneOff = true),
        purchase(6, "Made up pizza", 1500, 1, canceled = true),
        purchase(7, "Made up tea", 800, 1, reimbursed = 800),
      ),
      repayments = listOf(money("app|1", "Alex Rivera", 2000)),
    )
    val waiting = book(data).waitingRepayments().single()
    // Ones the $20.00 fits inside come first, newest first within each.
    assertEquals(listOf(2L, 1L, 3L), book(data).repaymentCandidates(waiting).map { it.itemId })
    assertEquals(RepaymentCandidate(2, "Made up market", today.minusDays(2), 2500), book(data).repaymentCandidates(waiting).first())
    assertEquals("Picked:  Dec 6  ·  Made up market  ·  \$25.00 unrepaid", PaymentAppAnswers.candidateLabel(book(data).repaymentCandidates(waiting).first(), true))
  }

  @Test
  fun typed_names_find_their_purchases_and_share_the_money_in_order() {
    val data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    val result = ops(data).matchRepaymentNamed("app|1", "cinema and blue plate")
    assertEquals("Marked \$40.00 from Alex Rivera repaid on Made up cinema and Blue Plate Diner", result.reply.text)
    assertEquals(OpResult("Which purchases was Alex Rivera's \$40.00 for?", true), ops(data).matchRepaymentNamed("app|1", " "))
    assertEquals(
      "Couldn't find a recent bowling purchase. Recent ones: Made up cinema, Dec 7, \$12.00 left; Made up market, Dec 6, \$25.00 left; Blue Plate Diner, Dec 5, \$30.00 left.",
      ops(data).matchRepaymentNamed("app|1", "bowling").reply.text,
    )
    assertEquals(
      "Couldn't find a recent bowling, golf and darts purchase. Recent ones: Made up cinema, Dec 7, \$12.00 left; Made up market, Dec 6, \$25.00 left; Blue Plate Diner, Dec 5, \$30.00 left.",
      ops(data).matchRepaymentNamed("app|1", "bowling, golf and darts").reply.text,
    )
  }

  @Test
  fun typed_names_keep_the_ones_found_and_say_the_rest() {
    val data = BudgetData(expenses = purchases, repayments = listOf(money("app|1", "Alex Rivera", 4000)))
    val some = ops(data).matchRepaymentNamed("app|1", "cinema and bowling")
    assertEquals(
      "Marked \$12.00 from Alex Rivera repaid on Made up cinema. Couldn't find a recent bowling purchase, so \$28.00 is left. Pick a purchase or say what the rest was. " +
        "Recent ones: Blue Plate Diner, Dec 5, \$30.00 left; Made up market, Dec 6, \$25.00 left.",
      some.reply.text,
    )
    assertEquals(listOf(BudgetWrite.AddRepaymentShare("app|1", "item-3", 1200, ANSWER), BudgetWrite.SetRepaymentAnswer("app|1", PaymentAppAnswers.PAID_BACK, null, ANSWER)), some.writes)

    // All of it used, nothing is left to ask about.
    val small = data.copy(repayments = listOf(money("app|1", "Alex Rivera", 1000)))
    assertEquals(
      "Marked \$10.00 from Alex Rivera repaid on Made up cinema. Couldn't find a recent bowling and golf purchase, and nothing is left of the payment for it.",
      ops(small).matchRepaymentNamed("app|1", "cinema, bowling and golf").reply.text,
    )
  }

  // ---- Set a card limit ----

  @Test
  fun set_a_card_limit_asks_for_a_card_and_an_amount_and_keeps_it() {
    val card = AccountRow("Made-up Card", "Card", 23540, today.toString(), position = 1)
    val data = BudgetData(accounts = listOf(card))
    assertEquals(OpResult("Which card?", true), ops(data).setCardLimit(null, 200000))
    assertEquals(OpResult("What's the card's limit?", true), ops(data).setCardLimit("Made-up Card", null))
    assertEquals(OpResult("What's the card's limit?", true), ops(data).setCardLimit("Made-up Card", 0))
    val result = ops(data).setCardLimit("Made-up Card", 200000)
    assertEquals("Made-up Card limit is now \$2,000.00", result.reply.text)
    assertEquals(listOf(BudgetWrite.SaveAccount(card.copy(limitCents = 200000))), result.writes)
    assertEquals(OpResult("Couldn't update Other card"), ops(data).setCardLimit("Other card", 200000))
  }

  @Test
  fun a_cards_closing_and_autopay_days_are_set_with_or_without_its_limit_and_cleared_with_0() {
    val card = AccountRow("Made-up Card", "Card", 23540, today.toString(), limitCents = 250000, position = 1)
    val data = BudgetData(accounts = listOf(card))

    val all = ops(data).setCardLimit("Made-up Card", 300000, "10", "20th")
    assertEquals("Made-up Card limit is now \$3,000.00. It closes on the 10th. Autopay is on the 20th", all.reply.text)
    assertEquals(listOf(BudgetWrite.SaveAccount(card.copy(limitCents = 300000, closeDay = 10, autopayDay = 20))), all.writes)

    // An empty field keeps what's there.
    val autopay = ops(data).setCardLimit("Made-up Card", null, "", "3")
    assertEquals("Made-up Card autopay is on the 3rd", autopay.reply.text)
    assertEquals(listOf(BudgetWrite.SaveAccount(card.copy(autopayDay = 3))), autopay.writes)
    assertEquals("Made-up Card closes on the 22nd", ops(data).setCardLimit("Made-up Card", null, "22", null).reply.text)

    val set = BudgetData(accounts = listOf(card.copy(closeDay = 22, autopayDay = 3)))
    val cleared = ops(set).setCardLimit("Made-up Card", null, "0", "None")
    assertEquals("Made-up Card has no closing day now. Autopay is off", cleared.reply.text)
    assertEquals(listOf(BudgetWrite.SaveAccount(card)), cleared.writes)
  }

  @Test
  fun a_cards_day_that_isnt_a_day_of_the_month_is_asked_about_and_nothing_changes() {
    val data = BudgetData(accounts = listOf(AccountRow("Made-up Card", "Card", 23540, today.toString(), limitCents = 250000, closeDay = 9, autopayDay = 3, position = 1)))
    assertEquals(OpResult("What day of the month does it close, such as 21?", true), ops(data).setCardLimit("Made-up Card", null, "32", ""))
    assertEquals(OpResult("What day of the month does it close, such as 21?", true), ops(data).setCardLimit("Made-up Card", 300000, "soon", ""))
    assertEquals(OpResult("What day of the month is autopay, such as 15?", true), ops(data).setCardLimit("Made-up Card", null, "", "40"))
    assertEquals(OpResult("What day of the month is autopay, such as 15?", true), ops(data).setCardLimit("Made-up Card", null, "10", "the end"))
    assertEquals(OpResult("What's the card's limit?", true), ops(data).setCardLimit("Made-up Card", null, "", ""))
  }

  // ---- Bank profiles ----

  @Test
  fun the_payment_app_export_columns_are_read_from_the_bank_profiles_and_must_name_the_four_needed() {
    assertEquals(PaymentAppColumns(), BankProfiles.parse("{}")!!.statements.paymentAppColumns)
    assertEquals(listOf("Complete"), BankProfiles.parse("{}")!!.statements.paymentAppDoneStatuses)
    val own = BankProfiles.parse("""{ "paymentApp": { "csvColumns": { "from": "Sender", "note": null }, "csvDoneStatuses": [] } }""")!!.statements
    assertEquals(PaymentAppColumns(from = "Sender", note = ""), own.paymentAppColumns)
    assertEquals(emptyList<String>(), own.paymentAppDoneStatuses)
    // Older files still have the email settings, which are passed over.
    assertFalse(BankProfiles.parse("""{ "paymentApp": { "senderDomains": ["made-up.example.com"], "receivedPattern": "x" } }""") == null)
    assertNull(BankProfiles.parse("""{ "paymentApp": { "csvColumns": { "id": "" } } }"""))
    assertNull(BankProfiles.parse("""{ "paymentApp": { "csvColumns": null } }"""))
    assertNull(BankProfiles.parse("""{ "paymentApp": { "csvDoneStatuses": null } }"""))
  }

  @Test
  fun checking_money_in_from_the_app_is_never_spending_and_money_out_is() {
    val (rows, _) = CheckingExports.read(
      "Date,Details,Amount,Balance\n12/02/2026,TAILSPIN PAY PAYMENT RECEIVED,40.00,1\n12/02/2026,TAILSPIN PAY PAYMENT TO MADE UP FRIEND,-12.00,1\n",
      today,
    )
    assertEquals(listOf(CheckingKind.Other, CheckingKind.Spending), rows.map { it.kind })
  }

  @Test
  fun checking_money_gets_a_same_money_numbered_by_the_payments_kept_that_day_for_that_amount() {
    // One kept already for Dec 5 and $18.50, from another checking row.
    val kept = RepaymentRow("checking|2026-12-05|MADE UP OTHER|1850|1", "Tailspin Pay", 1850, null, "2026-12-05", id = 1, sameMoney = "bank|2026-12-05|1850|1")
    val engine = StatementImport(BudgetData(repayments = listOf(kept)), today, now, zone)
    BankProfiles.use(BankProfiles.NONE) {
      engine.importStatement(
        "Date,Details,Amount,Balance\n12/05/2026,TAILSPIN PAY CASHOUT MADE UP ME,18.50,1\n12/05/2026,TAILSPIN PAY PAYMENT RECEIVED,18.50,1\n12/06/2026,TAILSPIN PAY PAYMENT RECEIVED,18.50,1\n"
      )
    }
    val added = engine.writes.filterIsInstance<BudgetWrite.AddRepayment>().map { it.row.sameMoney }
    assertEquals(listOf("bank|2026-12-05|1850|2", "bank|2026-12-05|1850|3", "bank|2026-12-06|1850|1"), added)
  }

  @Test
  fun import_questions_are_said_after_what_was_added() {
    assertEquals("1 payment from Tailspin Pay is waiting on Budget to say what it was.", ImportReply.describe(listOf(ImportResult(0, 0, questions = 1)), emptyList()))
    assertEquals("Added 1 purchase to Budget. 2 payments from Tailspin Pay are waiting on Budget to say what they were.", ImportReply.describe(listOf(ImportResult(1, 0, questions = 2)), emptyList()))
  }

  // ---- Shared cases ----

  @Test
  fun every_shared_payment_app_case_gives_the_expected_answers() {
    // Skipped until shared/budget/payment-app-vectors.json is there, as the Android test's assumeTrue does.
    val text = RepoFiles.textOrNull("shared/budget/payment-app-vectors.json") ?: return
    val root = Json.parseToJsonElement(text).jsonObject
    val cases = root.getValue("cases").jsonArray
    assertTrue(cases.size >= 7, "The shared file should hold at least 7 cases, has ${cases.size}")
    val failures = mutableListOf<String>()
    for (case in cases.map { it.jsonObject }) {
      val name = case.getValue("name").jsonPrimitive.content
      val expected = case["expected"]?.jsonObject ?: JsonObject(emptyMap())
      val actual = run(case)
      for ((key, value) in actual) if (expected[key] != value) failures += "$name.$key:\n  expected ${expected[key]}\n  actual   $value"
    }
    if (failures.isNotEmpty()) fail("${failures.size} differences:\n" + failures.joinToString("\n"))
  }

  /** A case's steps in order, each read over the rows as the steps before it left them, as the PC's runner does. */
  private fun run(case: JsonObject): JsonObject {
    var data = BudgetVectorsTest().data(case.getValue("tables").jsonObject)
    val day = LocalDate.parse(case.getValue("today").jsonPrimitive.content)
    val at = day.atTime(12, 0)
    val replies = ArrayList<JsonElement>()
    for (step in case.getValue("steps").jsonArray.map { it.jsonObject }) {
      val key = (step["key"] as? JsonPrimitive)?.contentOrNull
      val ops = BudgetOps(data, day, at, zone)
      val result: OpResult? = when (val kind = step.getValue("do").jsonPrimitive.content) {
        "share" -> ops.sharePayment(key!!, pairs(step.getValue("shares")), (step["rest"] as? JsonPrimitive)?.contentOrNull)
        "pick" -> ops.matchRepaymentTo(key!!, step.getValue("item").jsonPrimitive.long)
        "typed" -> ops.matchRepaymentNamed(key!!, step.getValue("text").jsonPrimitive.content)
        "income" -> ops.countRepaymentAsIncome(key!!)
        "moved" -> ops.clearRepayment(key!!)
        "reopen" -> ops.reopenRepayment(key!!)
        "split" -> {
          replies.add(JsonArray(PaymentAppAnswers.split(step.getValue("cents").jsonPrimitive.long, pairs(step.getValue("picked"))).map { JsonArray(listOf(JsonPrimitive(it.first), JsonPrimitive(it.second))) }))
          null
        }
        else -> error("No step called $kind.")
      }
      if (result != null) {
        replies += JsonPrimitive(result.reply.text)
        data = PaymentAppWrites.apply(data, result.writes)
      }
    }
    val book = BudgetBook(data, zone, null)
    val idOf = data.expenses.associate { it.uid to it.id }
    return JsonObject(
      mapOf(
        "replies" to JsonArray(replies),
        "left" to JsonArray(data.expenses.sortedBy { it.id }.map { row -> JsonArray(listOf(JsonPrimitive(row.id), row.amountCents?.let { JsonPrimitive(it - book.repaid(row)) } ?: JsonNull)) }),
        "income" to JsonArray(book.otherIncomeFor(day.year).map { JsonArray(listOf(JsonPrimitive(it.date.toString()), JsonPrimitive(it.source), JsonPrimitive(it.amountCents))) }),
        "waiting" to JsonArray(book.waitingRepayments().map { JsonPrimitive(it.key) }),
        "answered" to JsonArray(book.answeredRepayments(day).map { JsonPrimitive(PaymentAppAnswers.answered(it)) }),
        // Only the shares that count: the ones carrying their payment's current answer_id.
        "shares" to JsonArray(
          data.repaymentShares.filter { share -> share.answerId != null && data.repayments.any { it.answerId == share.answerId } }
            .map { Triple(it.repaymentKey, idOf[it.itemUid] ?: 0L, it.cents) }.sortedWith(compareBy({ it.first }, { it.second }))
            .map { JsonArray(listOf(JsonPrimitive(it.first), JsonPrimitive(it.second), JsonPrimitive(it.third))) }
        ),
      )
    )
  }

  private fun pairs(node: JsonElement): List<Pair<Long, Long>> = node.jsonArray.map { it.jsonArray[0].jsonPrimitive.long to it.jsonArray[1].jsonPrimitive.long }

}

private const val ANSWER = "made-up-answer"

/** Payment app writes applied to rows in memory, the way BudgetStore stores them. */
object PaymentAppWrites {
  fun apply(data: BudgetData, writes: List<BudgetWrite>): BudgetData {
    val repayments = data.repayments.toMutableList()
    val shares = data.repaymentShares.toMutableList()
    var accounts = data.accounts
    for (write in writes) {
      when (write) {
        is BudgetWrite.AddRepayment -> if (repayments.none { it.importKey == write.row.importKey }) repayments += write.row.copy(id = (repayments.maxOfOrNull { it.id } ?: 0) + 1)
        is BudgetWrite.AddRepaymentShare -> {
          val at = shares.indexOfFirst { it.answerId == write.answerId && it.itemUid == write.itemUid }
          if (at >= 0) shares[at] = shares[at].copy(cents = shares[at].cents + write.cents)
          else shares += RepaymentShareRow(write.repaymentKey, write.itemUid, write.cents, (shares.maxOfOrNull { it.id } ?: 0) + 1, write.answerId)
        }
        is BudgetWrite.SetRepaymentAlsoKey -> repayments.replaceEach { if (it.importKey == write.repaymentKey) it.copy(alsoKey = write.alsoKey) else it }
        is BudgetWrite.SetRepaymentAnswer ->
          repayments.replaceEach { if (it.importKey == write.repaymentKey) it.copy(status = write.status, rest = write.rest, answerId = write.answerId) else it }
        is BudgetWrite.DeleteRepaymentShares -> shares.removeAll { it.repaymentKey == write.repaymentKey || (write.answerId != null && it.answerId == write.answerId) }
        is BudgetWrite.SaveAccount -> accounts = accounts.map { if (it.name == write.account.name) write.account else it }
        else -> fail("Payment app money doesn't write $write")
      }
    }
    return data.copy(repayments = repayments, repaymentShares = shares, accounts = accounts)
  }
}
