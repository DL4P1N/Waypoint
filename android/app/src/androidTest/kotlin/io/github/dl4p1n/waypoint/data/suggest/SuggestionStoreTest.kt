package io.github.dl4p1n.waypoint.data.suggest

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.suggest.ItemRefs
import io.github.dl4p1n.waypoint.core.suggest.SuggestionHabits
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.cards.CardRef
import io.github.dl4p1n.waypoint.data.cards.CardRepository
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.data.session.SessionRepository
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the suggestion keeps and learns from, against a real Room database with the clock moved by hand. */
@RunWith(AndroidJUnit4::class)
class SuggestionStoreTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val today = LocalDate.of(2026, 11, 2)
  private var now: LocalDateTime = today.atTime(10, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository
  private lateinit var sessions: SessionRepository
  private lateinit var cards: CardRepository
  private lateinit var store: SuggestionStore

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(context)
    val clock = Now { now }
    todo = TodoRepository(db, clock)
    store = SuggestionStore(db.suggestion(), SuggestionMemory.InMemory())
    sessions = SessionRepository(db, clock, todo).also { it.suggestion = store }
    cards = CardRepository(db, clock, todo, sessions).also { it.suggestion = store }
  }

  @After fun close() = db.close()

  private suspend fun ring(title: String, kind: ItemKind = ItemKind.Task): CardRef {
    val at = now.plusMinutes(1)
    val item = todo.add(Item(0, kind, title, at.toLocalDate(), at.toLocalTime(), remindBeforeMinutes = 0))
    now = at
    val fired = todo.fireDue().single { it.item.id == item.id }
    cards.shown(fired)
    return CardRef.of(fired)
  }

  private suspend fun answers() = db.suggestion().answersSince("")

  @Test
  fun not_now_on_a_card_with_start_is_kept_and_passes_the_item_over_for_a_while() = runTest {
    val card = ring("Write the made-up essay")
    cards.answer(card, CardButton.NotNow)

    val answer = answers().single()
    assertEquals("NotNow", answer.answer)
    assertEquals(card.itemId, answer.itemId)
    assertTrue("a synced row gets a uid", answer.uid.isNotEmpty())
    assertTrue(answer.changedAt.endsWith("Z"))
    assertEquals(setOf(ItemRefs.of(card.itemId)), store.declined(now.plusMinutes(14)))
    assertTrue(store.declined(now.plusMinutes(16)).isEmpty())
  }

  @Test
  fun start_on_a_card_is_kept_and_a_plain_reminder_keeps_nothing() = runTest {
    cards.start(ring("Email the made-up club"))
    cards.answer(ring("Water the made-up plants", ItemKind.Reminder), CardButton.NotNow)

    assertEquals(listOf("Started"), answers().map { it.answer })
  }

  @Test
  fun pause_on_a_session_passes_its_task_over() = runTest {
    val item = todo.add(Item(0, ItemKind.Task, "Tidy the made-up desk", today))
    sessions.start(item.id)
    sessions.pause()

    assertEquals(setOf(ItemRefs.of(item.id)), store.declined(now.plusMinutes(1)))
  }

  @Test
  fun skips_last_for_the_day() {
    store.skip("item:4", now)
    assertEquals(setOf("item:4"), store.skipped(now.plusHours(3)))
    assertTrue(store.skipped(now.plusDays(1)).isEmpty())
  }

  @Test
  fun habits_are_learned_from_finished_sessions_and_reminder_answers() = runTest {
    val item = todo.add(Item(0, ItemKind.Task, "Made-up chore", today.plusDays(3)))
    val sql = db.openHelper.writableDatabase
    for (day in 1L..5L) {
      val started = Formats.storeMoment(today.minusDays(day).atTime(9, 0))
      val ended = Formats.storeMoment(today.minusDays(day).atTime(9, 35))
      sql.execSQL(
        "INSERT INTO activation_sessions (item_id, task_title, action, status, started_at, ended_at, method, queue, smaller_count, went_stale) " +
          "VALUES (${item.id}, 'Made-up chore', 'Open it', 'Finished', '$started', '$ended', 'todo', '[]', 0, 0)"
      )
      db.suggestion().answer(ReminderAnswerEntity(answeredAt = Formats.storeMoment(today.minusDays(day).atTime(10, 30))!!, itemId = item.id, answer = "NotNow"))
    }

    val habits = store.habits(now)

    assertEquals(35, habits.learnedTaskMinutes)
    assertTrue(habits.isHardTime(now))
    assertEquals(SuggestionHabits.DEFAULTS.stepMinutes, habits.stepMinutes)
  }
}
