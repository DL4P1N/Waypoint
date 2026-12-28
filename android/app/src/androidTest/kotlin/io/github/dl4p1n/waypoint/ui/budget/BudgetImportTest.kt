package io.github.dl4p1n.waypoint.ui.budget

import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.budget.DateOrderUnclear
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Budget's + menu imports bank files through Android's file picker. The picker is stood in for by a registry that
 * answers with made-up files at once, so the test goes through the same result path the picker's answer takes.
 */
@RunWith(AndroidJUnit4::class)
class BudgetImportTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate(2026, 11, 2)
  private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
  private lateinit var db: WaypointDatabase
  private lateinit var repo: BudgetStore
  private val files = mutableListOf<File>()

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(context)
    repo = BudgetStore(db, { today.atTime(10, 0) }, TimeZone.UTC)
    runBlocking {
      repo.change { addCategory("Groceries", 32000, BudgetPeriod.Month) }
      repo.change { addCategory("Fun", 8000, BudgetPeriod.Month) }
    }
  }

  @After
  fun close() {
    db.close()
    files.forEach { it.delete() }
  }

  /** A made-up bank file in the app's cache. */
  private fun file(name: String, text: String): Uri = Uri.fromFile(File(context.cacheDir, name).also { it.writeText(text); files += it })

  /** Shows the page with a picker that answers [picked] and keeps what it was asked for. */
  private fun show(picked: List<Uri>, asked: MutableList<Any?>) {
    val registry = object : ActivityResultRegistry() {
      override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        asked += input
        dispatchResult(requestCode, picked)
      }
    }
    val owner = object : ActivityResultRegistryOwner {
      override val activityResultRegistry = registry
    }
    compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { WaypointTheme { BudgetRoute(BudgetViewModel(repo)) } } }
  }

  private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

  @Test
  fun a_card_export_picked_from_plus_goes_in_and_shows_on_purchases() {
    val export = file(
      "made-up-contoso.csv",
      "Transaction Date,Description,Category,Amount\n11/01/2026,MADE UP NOODLE BAR,Restaurants,18.40\n11/02/2026,MADE UP HARDWARE,,9.99\n11/02/2026,PAYMENT THANK YOU,,-50.00\n",
    )
    val empty = file("made-up-empty.csv", "")
    val asked = mutableListOf<Any?>()
    show(listOf(export, empty), asked)

    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.IMPORT).assertTextEquals(IMPORT_LABEL).performClick()
    waitFor("Added 2 purchases to Budget.")
    compose.onNode(hasText("Added 2 purchases to Budget. 1 file couldn't be imported. That file is empty.")).assertExists()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Purchases")
    assertEquals(listOf("text/csv", "text/*"), (asked.single() as Array<*>).toList())

    val stored = runBlocking { repo.snapshot() }
    assertEquals(
      listOf("Contoso Card|2026-11-01|MADE UP NOODLE BAR|1840|1", "Contoso Card|2026-11-02|MADE UP HARDWARE|999|1"),
      stored.expenses.mapNotNull { it.importKey },
    )
    assertEquals(listOf("Contoso Card"), stored.expenses.map { it.account }.distinct())
    assertEquals(listOf("Contoso Card|2026-11-02|PAYMENT THANK YOU|5000|1"), stored.cardPayments.map { it.importKey })
  }

  @Test
  fun the_same_file_again_adds_nothing() {
    val export = file("made-up-again.csv", "Transaction Date,Description,Amount\n11/01/2026,MADE UP DELI,7.25\n")
    show(listOf(export), mutableListOf())
    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.IMPORT).performClick()
    waitFor("Added 1 purchase to Budget.")
    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.IMPORT).performClick()
    waitFor("Nothing new. That one was already counted.")
    assertEquals(1, runBlocking { repo.snapshot() }.expenses.size)
  }

  @Test
  fun a_file_whose_dates_read_both_ways_asks_which_comes_first() {
    repo = BudgetStore(db, { today.atTime(10, 0) }, TimeZone.UTC, monthFirstRegion = { false })
    val export = file("made-up-march.csv", "Transaction Date,Description,Amount\n01/03/2026,MADE UP NOODLE BAR,18.40\n05/03/2026,MADE UP HARDWARE,9.99\n")
    show(listOf(export), mutableListOf())

    compose.onNodeWithTag(BudgetTags.ADD).performClick()
    compose.onNodeWithTag(BudgetTags.IMPORT).performClick()
    waitFor(DateOrderUnclear.QUESTION)
    compose.onNode(hasText("01/03/2026 could be Mar 1 or Jan 3. The answer is remembered for Contoso Card files.")).assertExists()
    compose.onNodeWithTag(BudgetFormTags.choice("first", "The month (Jan 3)")).assertExists()
    compose.onNodeWithTag(BudgetFormTags.choice("first", "The day (Mar 1)")).performClick()
    compose.onNodeWithText("Import").performClick()

    waitFor("Added 2 purchases to Budget.")
    compose.onNodeWithTag(BudgetFormTags.FORM).assertDoesNotExist()
    assertEquals(listOf("2026-03-01", "2026-03-05"), runBlocking { repo.snapshot() }.expenses.map { it.dueDate })
  }
}
