package io.github.dl4p1n.waypoint.data.cards

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardRules
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.session.SessionRepository
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Reminder cards' answers, "after this" and Start sessions against a real Room database, with the clock moved by hand. */
@RunWith(AndroidJUnit4::class)
class CardsAndSessionsTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val today = LocalDate.of(2026, 11, 2)
  private var now: LocalDateTime = today.atTime(10, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository
  private lateinit var sessions: SessionRepository
  private lateinit var cards: CardRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(context)
    val clock = Now { now }
    todo = TodoRepository(db, clock)
    sessions = SessionRepository(db, clock, todo, zone = { ZoneOffset.UTC })
    cards = CardRepository(db, clock, todo, sessions)
  }

  @After fun close() = db.close()

  /** A task due now, with its reminder fired and its card shown. */
  private suspend fun ringTask(title: String = "Write the made up essay", kind: ItemKind = ItemKind.Task): FiredReminder {
    val at = now.plusMinutes(1)
    val item = todo.add(Item(0, kind, title, at.toLocalDate(), at.toLocalTime(), remindBeforeMinutes = 0))
    now = at
    val fired = todo.fireDue().single { it.item.id == item.id }
    cards.shown(fired)
    return fired
  }

  private suspend fun due(at: LocalDateTime): List<FiredReminder> {
    now = at
    return todo.fireDue()
  }

  @Test
  fun more_time_brings_it_back_once_in_ten_minutes_as_the_follow_up() = runTest {
    val fired = ringTask()

    assertEquals("Back once in 10 minutes: Write the made up essay", cards.answer(CardRef.of(fired), CardButton.MoreTime))

    assertTrue(due(now.plusMinutes(9)).isEmpty())
    val back = due(now.plusMinutes(1)).single()
    assertTrue(back.reminder.followUp)
    val plan = cards.plan(CardRef.of(back))!!.second
    assertEquals(listOf(CardButton.Start, CardButton.Done, CardButton.Skip), plan.buttons)
  }

  @Test
  fun skip_says_it_stays_on_the_list_and_nothing_comes_back() = runTest {
    val fired = ringTask()

    assertEquals("Okay. Write the made up essay is still on your list.", cards.answer(CardRef.of(fired), CardButton.Skip))

    assertTrue(due(now.plusDays(1)).isEmpty())
    assertFalse(todo.find(fired.item.id)!!.done)
  }

  @Test
  fun done_finishes_it_and_got_it_only_closes_the_card() = runTest {
    val fired = ringTask()
    assertEquals("Done: Write the made up essay", cards.answer(CardRef.of(fired), CardButton.Done))
    assertTrue(todo.find(fired.item.id)!!.done)

    val eventCard = CardRef.of(ringTask("Made up study group", ItemKind.Event))
    val event = todo.find(eventCard.itemId)!!
    assertEquals(listOf(CardButton.GotIt, CardButton.NotNow), cards.plan(eventCard)!!.second.buttons)
    assertNull(cards.answer(eventCard, CardButton.GotIt))
    assertFalse(todo.find(event.id)!!.done)
  }

  @Test
  fun a_card_swiped_away_comes_back_once_quietly_and_not_again() = runTest {
    val fired = ringTask()

    cards.dismissed(CardRef.of(fired))

    assertTrue(due(now.plusMinutes(14)).isEmpty())
    val back = due(now.plusMinutes(1)).single()
    assertTrue(back.reminder.cameBack)
    // It's the same card again, so it still offers 10 more minutes.
    assertTrue(CardButton.MoreTime in cards.plan(CardRef.of(back))!!.second.buttons)

    cards.dismissed(CardRef.of(back))
    assertTrue(due(now.plusHours(2)).isEmpty())
  }

  @Test
  fun a_card_answered_meanwhile_does_not_come_back() = runTest {
    val fired = ringTask()
    cards.dismissed(CardRef.of(fired))

    todo.finish(fired.item.id)

    assertTrue(due(now.plusMinutes(30)).isEmpty())
  }

  @Test
  fun answering_in_the_app_after_a_swipe_drops_the_come_back() = runTest {
    val fired = ringTask()
    cards.dismissed(CardRef.of(fired))

    cards.answer(CardRef.of(fired), CardButton.Skip)

    assertTrue(due(now.plusMinutes(30)).isEmpty())
  }

  @Test
  fun a_card_with_start_left_up_half_an_hour_is_held_once_and_comes_back_once() = runTest {
    val fired = ringTask()
    val shownAt = now
    assertEquals(shownAt.plusMinutes(30), cards.nextCheckAt())

    now = shownAt.plusMinutes(29)
    assertEquals(0, cards.holdUnanswered())
    now = shownAt.plusMinutes(30)
    assertEquals(1, cards.holdUnanswered())
    assertEquals(0, cards.holdUnanswered())
    assertNull(cards.nextCheckAt())

    assertEquals(fired.item.id, cards.takeAfterThis()?.id)
    assertNull(cards.takeAfterThis())
  }

  @Test
  fun answering_or_swiping_the_card_means_nothing_is_held() = runTest {
    val answered = ringTask("Made up reading")
    cards.answer(CardRef.of(answered), CardButton.MoreTime)
    val swiped = ringTask("Made up lab report")
    cards.dismissed(CardRef.of(swiped))

    now = now.plusMinutes(31)
    assertEquals(0, cards.holdUnanswered())
    assertNull(cards.takeAfterThis())
  }

  @Test
  fun a_held_item_started_or_finished_meanwhile_is_not_brought_back() = runTest {
    val essay = ringTask()
    now = now.plusMinutes(30)
    cards.holdUnanswered()
    todo.finish(essay.item.id)
    assertNull(cards.takeAfterThis())

    val reading = ringTask("Made up reading")
    now = now.plusMinutes(30)
    cards.holdUnanswered()
    sessions.start(reading.item.id)
    assertNull(cards.takeAfterThis())
  }

  @Test
  fun only_the_newest_hold_is_kept() = runTest {
    val older = todo.add(Item(0, ItemKind.Task, "Made up older task", today))
    val newer = todo.add(Item(0, ItemKind.Task, "Made up newer task", today))

    cards.hold(newer.id, now)
    cards.hold(older.id, now.minusMinutes(5))

    assertEquals(newer.id, cards.takeAfterThis()?.id)
    assertNull(cards.takeAfterThis())
  }

  @Test
  fun start_on_the_card_starts_a_session_with_the_ready_first_action() = runTest {
    val fired = ringTask()

    val reply = cards.start(CardRef.of(fired))

    assertEquals("Your only job right now: Open it and look at it for ten seconds. You don't have to do the rest yet.", reply.text)
    val session = sessions.active()!!
    assertEquals(fired.item.id, session.itemId)
    assertEquals("reminder", session.method)
  }

  @Test
  fun start_with_a_tiny_step_goes_one_smaller_straight_away() = runTest {
    val task = todo.add(Item(0, ItemKind.Task, "Made up reading", today))
    todo.add(Item(0, ItemKind.Task, "Find the made up chapter", today, parentItemId = task.id))

    val reply = sessions.start(task.id, tinyStep = true)

    assertEquals("Smaller, then: Open it and look at it for ten seconds.", reply.text)
    assertEquals(listOf("Find the made up chapter"), reply.session!!.queue)
  }

  @Test
  fun did_it_checks_off_a_step_and_moves_to_the_next() = runTest {
    val task = todo.add(Item(0, ItemKind.Task, "Made up reading", today))
    val first = todo.add(Item(0, ItemKind.Task, "Find the made up chapter", today, parentItemId = task.id))
    todo.add(Item(0, ItemKind.Task, "Read the made up pages", today, parentItemId = task.id))
    sessions.start(task.id)

    val reply = sessions.didIt()

    assertEquals("Next: Read the made up pages.", reply.text)
    assertTrue(todo.find(first.id)!!.done)
  }

  @Test
  fun pause_then_starting_the_same_task_picks_it_up_and_end_stops_it() = runTest {
    val task = todo.add(Item(0, ItemKind.Task, "Made up reading", today))
    sessions.start(task.id)
    sessions.smaller()
    sessions.smaller()

    assertEquals(SessionStatus.Paused, sessions.pause().session!!.status)
    assertNull(sessions.active())

    val back = sessions.start(task.id)
    assertEquals("Your only job right now: Get it on your screen or in your hands, and do nothing else yet. You don't have to do the rest yet.", back.text)

    val ended = sessions.end(back.session!!.id)
    assertEquals("Okay, stopped. Made up reading is still on your list.", ended.text)
    assertNull(sessions.current())
    assertEquals("That session already ended, so nothing changed.", sessions.end(back.session.id).text)
  }

  @Test
  fun try_two_minutes_checks_in_once_through_the_alarm() = runTest {
    val task = todo.add(Item(0, ItemKind.Task, "Made up reading", today))
    sessions.start(task.id)
    sessions.didIt()

    sessions.trial()
    assertEquals(now.plusMinutes(2), sessions.nextPromptAt())

    assertNull(sessions.takeDuePrompt())
    now = now.plusMinutes(2)
    assertEquals("Two minutes are up", sessions.takeDuePrompt()?.headline)
    assertNull(sessions.takeDuePrompt())
  }

  @Test
  fun a_saved_spot_is_picked_up_when_the_task_starts_again() = runTest {
    val task = todo.add(Item(0, ItemKind.Task, "Made up essay", today))

    val saved = sessions.saveSpot(SpotForm("Made up essay", "second paragraph", "Write the topic sentence", "https://docs.example.com/essay", "")) as SpotCheck.Ready
    assertEquals("Made up essay", saved.project)
    assertEquals(now, sessions.lastSpotSaved())

    val reply = sessions.start(task.id)

    assertEquals(
      "Last time you stopped at: second paragraph. Your only job right now: Write the topic sentence. You don't have to do the rest yet.",
      reply.text,
    )
    assertEquals("https://docs.example.com/essay", reply.session!!.resource)
  }

  @Test
  fun saved_spots_and_sessions_are_ready_to_sync() = runTest {
    val task = todo.add(Item(0, ItemKind.Task, "Made up essay", today))
    sessions.start(task.id)
    sessions.saveSpot(SpotForm("Made up essay", "page 2", "", "", ""))

    val spot = db.savedSpots().newestFirst().single()
    val session = db.sessions().all().single()
    assertEquals(36, spot.uid.length)
    assertEquals(36, session.uid.length)
    assertEquals("2026-11-02T10:00:00Z", spot.changedAt)
    assertFalse(spot.deleted)

    now = now.plusMinutes(5)
    sessions.didIt()
    val changed = db.sessions().all().single()
    assertEquals(session.uid, changed.uid)
    assertEquals("2026-11-02T10:05:00Z", changed.changedAt)
  }

  @Test
  fun an_empty_spot_is_not_saved() = runTest {
    assertEquals(SpotCheck.Problem("Write where you stopped or what's next, then save."), sessions.saveSpot(SpotForm("", "", "", "", "")))
    assertNull(sessions.lastSpotSaved())
  }

  @Test
  fun a_version_one_database_moves_to_the_new_tables_and_keeps_its_reminders() {
    val name = "migration-test.db"
    context.deleteDatabase(name)
    SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { old ->
      listOf(
        "CREATE TABLE IF NOT EXISTS `items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, `due_date` TEXT, `due_time` TEXT, `end_time` TEXT, `done` INTEGER NOT NULL, `done_at` TEXT, `repeat_minutes` INTEGER, `recurrence` TEXT, `canceled` INTEGER NOT NULL, `body` TEXT, `edited_at` TEXT, `usual_date` TEXT, `parent_item_id` INTEGER, `remind_before` INTEGER)",
        "CREATE INDEX IF NOT EXISTS `index_items_parent_item_id` ON `items` (`parent_item_id`)",
        "CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, `remind_at` TEXT NOT NULL, `message` TEXT, `follow_up` INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS `index_reminders_item_id` ON `reminders` (`item_id`)",
        "CREATE INDEX IF NOT EXISTS `index_reminders_remind_at` ON `reminders` (`remind_at`)",
        "CREATE TABLE IF NOT EXISTS `item_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `happened_at` TEXT NOT NULL, `action` TEXT NOT NULL, `item_id` INTEGER NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, `due_date` TEXT, `next_due_date` TEXT, `reminders` TEXT, `undoes_id` INTEGER, `hidden` INTEGER NOT NULL, `usual_date` TEXT)",
        "CREATE INDEX IF NOT EXISTS `index_item_history_item_id` ON `item_history` (`item_id`)",
        "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'd36e586e5cdde5bb26b3e59c7a62c77c')",
        "INSERT INTO items (kind, title, due_date, done, canceled) VALUES ('Task', 'Made up task', '2026-11-02', 0, 0)",
        "INSERT INTO reminders (item_id, remind_at, follow_up) VALUES (1, '2026-11-02T09:00:00', 1)",
      ).forEach(old::execSQL)
      old.version = 1
    }

    val migrated = Room.databaseBuilder(context, WaypointDatabase::class.java, name).addMigrations(*WaypointDatabase.MIGRATIONS).build()
    try {
      runTest {
        val reminder = migrated.reminders().forItem(1).single()
        assertTrue(reminder.followUp)
        assertFalse(reminder.cameBack)
        assertNull(reminder.dueOn)
        assertTrue(migrated.savedSpots().newestFirst().isEmpty())
        assertNotNull(migrated.items().find(1))
      }
    } finally {
      migrated.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun closing_cards_from_to_do_means_they_are_not_held() = runTest {
    val fired = ringTask()

    cards.closed(listOf(fired.item.id))

    now = now.plusMinutes(31)
    assertEquals(0, cards.holdUnanswered())
    assertTrue(CardRules.mayHold(fired.item))
  }
}
