package io.github.dl4p1n.waypoint.ui.budget

import io.github.dl4p1n.waypoint.budget.BudgetStore
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.PaymentAppAnswers
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.budget.BudgetAccountEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentShareEntity
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.UndoBarTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Payment app money on Budget's Overview, as the PC's card asks it: pick several purchases and set their shares with
 * the rest said, count it as income, call it moved money, and Change an answer. And Set a card limit from +.
 */
@RunWith(AndroidJUnit4::class)
class BudgetPaymentAppTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate(2026, 12, 8)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: BudgetStore
  private var diner = 0L
  private var market = 0L

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = BudgetStore(db, { today.atTime(10, 0) }, TimeZone.UTC)
    runBlocking {
      repo.change { addCategory("Meals out", 20000, BudgetPeriod.Month) }
      diner = repo.change { addExpense("Made up diner", 3000, "Meals out", today.minus(3, DateTimeUnit.DAY)) }!!.itemId!!
      market = repo.change { addExpense("Made up market", 2500, "Meals out", today.minus(2, DateTimeUnit.DAY)) }!!.itemId!!
      db.budget().insertRepayment(RepaymentEntity(importKey = "app|1", payer = "Alex Rivera", cents = 4000, note = "tacos and groceries", receivedOn = today.minus(1, DateTimeUnit.DAY).toString()))
    }
  }

  private fun waitFor(text: String, substring: Boolean = false) =
    compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }

  private fun waitForTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

  private fun waitGone(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty() }

  private fun show() = compose.setContent { WaypointTheme { BudgetRoute(BudgetViewModel(repo)) } }

  private val question = "\$40.00 came in from Alex Rivera for tacos and groceries on Dec 7. What was it?"

  @Test
  fun paid_back_picks_several_purchases_and_sets_their_shares_with_the_rest_said() {
    show()
    waitFor(question)
    compose.onNodeWithTag(BudgetTags.repaymentChoice("app|1", PaymentAppAnswers.PAID_BACK)).performScrollTo().performClick()
    compose.onNodeWithText(PaymentAppAnswers.PICK_PURCHASE).assertExists()
    // Picked in this order, the market is filled first.
    compose.onNodeWithTag(BudgetTags.candidate("app|1", market)).performScrollTo().performClick()
    compose.onNodeWithTag(BudgetTags.candidate("app|1", diner)).performScrollTo().performClick()
    compose.onNodeWithText("Picked:  Dec 6  ·  Made up market  ·  \$25.00 unrepaid").assertExists()
    compose.onNodeWithTag(BudgetTags.shares("app|1")).performScrollTo().performClick()

    compose.onNodeWithText("What Alex Rivera's \$40.00 paid back").assertExists()
    compose.onNodeWithTag(BudgetFormTags.field("share0")).assert(hasText("25.00"))
    compose.onNodeWithTag(BudgetFormTags.field("share1")).assert(hasText("15.00"))
    compose.onNodeWithText("The shares can add up to \$40.00 or less.").assertExists()
    compose.onNodeWithTag(BudgetFormTags.field("share1")).performTextClearance()
    compose.onNodeWithTag(BudgetFormTags.field("share1")).performTextInput("10")
    compose.onNodeWithTag(BudgetFormTags.choice("rest", PaymentAppAnswers.MOVED_CHOICE)).performClick()
    compose.onNodeWithText("Save").performClick()

    waitFor("Marked \$35.00 from Alex Rivera repaid on Made up market and Made up diner. The other \$5.00 won't count in your budget")
    waitFor("Answered lately")
    compose.onNodeWithText("\$40.00 from Alex Rivera, Dec 7: paid back Made up market and Made up diner, and \$5.00 was my own money moved").assertExists()
    val shares = runBlocking { db.budget().allRepaymentShares() }
    assertEquals(listOf(2500L, 1000L), shares.map { it.cents })
    // The new answer has its own ID, which both shares carry.
    val answer = runBlocking { db.budget().repaymentByKey("app|1")!!.answerId }
    assertTrue(answer != null && shares.all { it.answerId == answer })
  }

  @Test
  fun shares_that_leave_money_over_ask_what_the_rest_was_on_the_card() {
    runBlocking {
      val uid = db.budget().allExpenses().first { it.id == diner }.uid
      db.budget().updateRepayment(db.budget().repaymentByKey("app|1")!!.copy(status = PaymentAppAnswers.PAID_BACK, answerId = "made-up-answer"))
      db.budget().insertRepaymentShare(RepaymentShareEntity(repaymentKey = "app|1", itemUid = uid, cents = 3000, answerId = "made-up-answer"))
    }
    show()
    waitFor("\$30.00 of Alex Rivera's \$40.00 paid back Made up diner. \$10.00 is left. What was the rest?")
    compose.onNodeWithTag(BudgetTags.repaymentChoice("app|1", PaymentAppAnswers.INCOME)).performScrollTo().performClick()
    waitFor("Marked \$30.00 from Alex Rivera repaid on Made up diner. The other \$10.00 counts as income")
    waitFor("\$40.00 from Alex Rivera, Dec 7: paid back Made up diner, and \$10.00 was money earned or given")
    // More of the same answer keeps its ID, so the share still counts.
    assertEquals("made-up-answer", runBlocking { db.budget().repaymentByKey("app|1")!!.answerId })
  }

  @Test
  fun one_kept_on_its_purchase_from_before_has_no_change() {
    runBlocking { db.budget().updateRepayment(db.budget().repaymentByKey("app|1")!!.copy(status = PaymentAppAnswers.SETTLED)) }
    show()
    waitFor("\$40.00 from Alex Rivera, Dec 7: paid back a purchase (kept on the purchase from before)")
    compose.onNodeWithTag(BudgetTags.change("app|1")).assertDoesNotExist()
  }

  @Test
  fun income_and_moved_answer_it_and_change_asks_again() {
    show()
    waitFor(question)
    compose.onNodeWithTag(BudgetTags.repaymentChoice("app|1", PaymentAppAnswers.INCOME)).performScrollTo().performClick()
    waitFor("\$40.00 from Alex Rivera counts as income")
    waitFor("\$40.00 from Alex Rivera, Dec 7: money earned or given")
    waitGone(question)

    compose.onNodeWithTag(BudgetTags.change("app|1")).performScrollTo().performClick()
    waitFor("Asking again about \$40.00 from Alex Rivera")
    waitFor(question)

    compose.onNodeWithTag(BudgetTags.repaymentChoice("app|1", PaymentAppAnswers.MOVED)).performScrollTo().performClick()
    waitFor("\$40.00 from Alex Rivera won't count in your budget")
    waitFor("\$40.00 from Alex Rivera, Dec 7: my own money moved")
    assertEquals(PaymentAppAnswers.MOVED, runBlocking { db.budget().repaymentByKey("app|1")!!.status })
  }

  @Test
  fun set_a_card_limit_with_no_card_says_to_add_one_and_the_import_label_shows_whole() {
    show()
    waitFor(question)
    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithText(IMPORT_LABEL).assertIsDisplayed()
    compose.onNodeWithTag(BudgetTags.addChoice(AddChoice.Limit)).performClick()
    waitFor(BudgetOps.NO_CARDS_FOR_LIMIT)
    compose.onNodeWithTag(UndoBarTags.BAR).assertExists()
  }

  @Test
  fun set_a_card_limit_keeps_the_cards_new_limit() {
    runBlocking { db.budget().insertAccount(BudgetAccountEntity(name = "Made-up Card", kind = "Card", balanceCents = 23540, updatedOn = today.toString(), limitCents = 150000, position = 1)) }
    show()
    waitFor(question)
    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.addChoice(AddChoice.Limit)).performClick()
    waitFor("Set a card limit")
    compose.onNodeWithText("Made-up Card  ·  \$1,500.00 limit").assertExists()
    compose.onNodeWithTag(BudgetFormTags.field("amount")).performTextInput("2000")
    compose.onNodeWithText("Save").performClick()
    waitFor("Made-up Card limit is now \$2,000.00")
    assertEquals(200000L, runBlocking { db.budget().allAccounts().single().limitCents })
  }
}
