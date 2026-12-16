package io.github.dl4p1n.waypoint.ui.budget

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.find.FoundPage
import io.github.dl4p1n.waypoint.find.FoundTarget
import io.github.dl4p1n.waypoint.find.FoundThing
import io.github.dl4p1n.waypoint.data.FindRepository
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.UndoBarTags
import io.github.dl4p1n.waypoint.ui.find.FindRoute
import io.github.dl4p1n.waypoint.ui.find.FindTags
import io.github.dl4p1n.waypoint.ui.find.FindViewModel
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Budget page, To do's money line and Find's purchases, on a database in memory with a made-up budget. */
@RunWith(AndroidJUnit4::class)
class BudgetScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: BudgetStore
  private var market = 0L
  private var lastMonth = 0L

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = BudgetStore(db, { today.atTime(10, 0).toKotlinLocalDateTime() }, TimeZone.UTC)
    runBlocking {
      repo.change { addCategory("Groceries", 32000, BudgetPeriod.Month) }
      repo.change { addCategory("Fun", 8000, BudgetPeriod.Month) }
      market = repo.change { addExpense("Made up market", 4312, "Groceries", today.toKotlinLocalDate()) }!!.itemId!!
      lastMonth = repo.change { addExpense("Made up cinema", 1400, "Fun", LocalDate.of(2026, 10, 20).toKotlinLocalDate()) }!!.itemId!!
      repo.change { addWait("Made up headphones", 7900, "48", "") }
      db.evening().insertPreference(PreferenceEntity(value = "90000", uid = PreferenceEntity.uidFor("monthly_budget_cents")))
    }
  }

  private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

  private fun waitForTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

  private fun show(viewModel: BudgetViewModel = BudgetViewModel(repo)) = compose.setContent { WaypointTheme { BudgetRoute(viewModel) } }

  @Test
  fun budget_opens_on_the_overview_and_each_section_has_its_own_title() {
    show()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Budget")
    waitForTag(BudgetTags.SAFE)
    // $900 for November, less $43.12 today, over the 29 days left: $31.03 a day, and today's purchase comes out of it.
    compose.onNodeWithText("Safe to spend today").assertExists()

    compose.onNodeWithTag(BudgetTags.section(BudgetSection.Purchases)).performScrollTo().performClick()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Purchases")
    waitFor("\$43.12 spent of \$400.00 budgeted")
    compose.onNodeWithText("November 2026").assertExists()

    compose.onNodeWithTag(BudgetTags.section(BudgetSection.Waiting)).performScrollTo().performClick()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Waiting purchases")
    waitFor("Made up headphones")
    compose.onNodeWithText("Waiting purchases  ·  1").assertExists()

    compose.onNodeWithTag(BudgetTags.section(BudgetSection.Payday)).performScrollTo().performClick()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Until payday")
    waitFor("No pay schedule yet.", substring = true)
  }

  private fun waitFor(text: String, substring: Boolean) =
    compose.waitUntil(5_000) { compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }

  @Test
  fun a_purchase_added_with_plus_shows_under_its_category_and_can_be_taken_back() {
    show()
    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.addChoice(AddChoice.Expense)).performClick()
    compose.onNodeWithText("New expense").assertExists()
    compose.onNodeWithTag(BudgetFormTags.field("title")).performTextInput("Made up bakery")
    compose.onNodeWithTag(BudgetFormTags.field("amount")).performTextInput("12.5")
    compose.onNodeWithTag(BudgetFormTags.choice("category", "Groceries")).performClick()
    compose.onNodeWithText("Add").performClick()

    waitFor("Added \$12.50 for Made up bakery")
    val added = runBlocking { repo.snapshot() }.expenses.single { it.title == "Made up bakery" }
    assertEquals("Groceries", added.category)
    assertEquals(1250L, added.amountCents)

    compose.onNodeWithTag(BudgetTags.section(BudgetSection.Purchases)).performScrollTo().performClick()
    waitForTag(BudgetTags.category("Groceries"))
    compose.onNodeWithTag(BudgetTags.category("Groceries")).performClick()
    waitForTag(BudgetTags.purchase(added.id))

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { runBlocking { repo.snapshot() }.expenses.single { it.id == added.id }.canceled }
  }

  @Test
  fun a_form_asks_again_when_something_is_missing_and_stays_open() {
    show()
    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.addChoice(AddChoice.Expense)).performClick()
    compose.onNodeWithTag(BudgetFormTags.field("title")).performTextInput("Made up bakery")
    compose.onNodeWithTag(BudgetFormTags.field("amount")).performTextInput("twelve")
    compose.onNodeWithText("Add").performClick()
    compose.onNodeWithTag(BudgetFormTags.ANSWER).assertTextEquals("Try an amount like 12.50.")
    compose.onNodeWithText("New expense").assertExists()
  }

  @Test
  fun deleting_a_purchase_from_its_menu_offers_undo() {
    show()
    compose.onNodeWithTag(BudgetTags.section(BudgetSection.Purchases)).performScrollTo().performClick()
    waitForTag(BudgetTags.category("Groceries"))
    compose.onNodeWithTag(BudgetTags.category("Groceries")).performClick()
    waitForTag(BudgetTags.purchaseMore(market))
    compose.onNodeWithTag(BudgetTags.purchaseMore(market)).performClick()
    compose.onNodeWithText("Delete").performClick()

    waitFor("Deleted \$43.12 for Made up market")
    compose.waitUntil(5_000) { runBlocking { repo.snapshot() }.expenses.single { it.id == market }.canceled }
    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { !runBlocking { repo.snapshot() }.expenses.single { it.id == market }.canceled }
    compose.onNodeWithTag(UndoBarTags.BAR).assertDoesNotExist()
  }

  @Test
  fun a_purchase_from_find_opens_in_its_month_with_its_category_open() {
    show(BudgetViewModel(repo, found = lastMonth))
    waitForTag(BudgetTags.purchase(lastMonth))
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Purchases")
    compose.onNodeWithText("October 2026").assertExists()
  }

  @Test
  fun to_do_shows_safe_to_spend_and_opens_budget() {
    var opened = false
    compose.setContent { WaypointTheme { BudgetMoneyLine(repo, onOpen = { opened = true }) } }
    // $900 over November's 29 days left is $31.03, and the $43.12 spent today takes all of it, so the line waits.
    compose.waitUntil(2_000) { true }
    compose.onNodeWithTag(MoneyLineTags.LINE).assertDoesNotExist()

    runBlocking { repo.change { deletePurchase(market) } }
    waitFor("Safe to spend today: \$31.03")
    compose.onNodeWithTag(MoneyLineTags.LINE).performClick()
    assertTrue(opened)
  }

  @Test
  fun find_anywhere_finds_purchases_and_says_where_they_are() {
    val lists = ListsRepository(db, TodoRepository(db, Now { today.atTime(10, 0) }), Now { today.atTime(10, 0) })
    val opened = mutableListOf<FoundThing>()
    val find = FindViewModel(FindRepository(db, lists, budget = repo)::read, hasBudget = true)
    compose.setContent { WaypointTheme { FindRoute(find, onOpen = { opened += it }) } }

    compose.onNodeWithTag(FindTags.BOX).performTextInput("cinema")
    waitFor("1 found")
    compose.onNodeWithText("Budget").assertExists()
    compose.onNodeWithText("Made up cinema").assertExists()
    compose.onNodeWithTag(FindTags.result(0)).performClick()
    assertEquals(FoundPage.Budget, opened.single().page)
    assertEquals(FoundTarget.Purchase(lastMonth), opened.single().target)
    assertFalse(opened.single().where.isEmpty())
  }
}
