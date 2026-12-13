package io.github.dl4p1n.waypoint.ui.lists

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.todo.ListPrefs
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import io.github.dl4p1n.waypoint.ui.todo.TodoViewModel
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The To do box sends "buy milk" to Shopping and keeps everything else on To do. Made-up lines only. */
@RunWith(AndroidJUnit4::class)
class ToDoCaptureToListTest {
  private object Prefs : ListPrefs {
    override var hideDone = false
  }

  @Test
  fun buy_goes_on_shopping_and_the_rest_stays_on_to_do() = runBlocking {
    val db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val now = Now { LocalDate.of(2026, 11, 2).atTime(10, 0) }
    val todo = TodoRepository(db, now)
    val lists = ListsRepository(db, todo, now)
    val bus = MessageBus()
    val viewModel = TodoViewModel(todo, Prefs, bus, lists = lists)

    assertTrue(viewModel.capture("buy oat milk"))
    // To do shows what it did on its bar at the top.
    withTimeout(5_000) { viewModel.state.first { it.bar?.text == "Added oat milk to Shopping" } }
    assertTrue(viewModel.capture("buy a gift by friday"))
    withTimeout(5_000) { todo.observeList().first { items -> items.any { it.title == "Buy a gift" } } }

    assertEquals(listOf("oat milk"), lists.observeOverview().first().first { it.name == Lists.SHOPPING }.entries.map { it.text })
    assertEquals(listOf("Buy a gift"), todo.observeList().first().map { it.title })
    db.close()
  }
}
