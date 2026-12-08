package io.github.dl4p1n.waypoint.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** To do's filters: the migration that brings them, and making, filing, removing and restoring. */
@RunWith(AndroidJUnit4::class)
class TodoFiltersDataTest {
  @get:Rule val migrations = MigrationTesting.helper()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var filters: FilterRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val now = Now { today.atTime(10, 0) }
    repo = TodoRepository(db, now)
    filters = FilterRepository(db, now)
  }

  @After fun close() = db.close()

  @Test
  fun version_3_adds_filters_and_keeps_items_as_personal() {
    val upgraded =
      MigrationTesting.upgrade(migrations, from = 2) { old ->
        old.execSQL("INSERT INTO items (id, kind, title, done, canceled, uid, changed_at) VALUES (1, 'Task', 'Made up errand', 0, 0, 'u1', 'c1')")
      }
    assertEquals(listOf<String?>(null), MigrationTesting.rows(upgraded, "SELECT filter_id FROM items").map { it["filter_id"] })
    assertEquals(0, MigrationTesting.rows(upgraded, "SELECT * FROM todo_filters").size)
    upgraded.close()
  }

  @Test
  fun personal_is_made_once() = runBlocking {
    filters.ensurePersonal()
    filters.ensurePersonal()

    assertEquals(listOf("Personal"), filters.observe().first().map { it.name })
  }

  @Test
  fun a_filter_is_made_after_the_others_with_its_own_uid_and_names_cannot_repeat() = runBlocking {
    filters.ensurePersonal()
    val work = filters.create(" Made up work ").filter!!

    assertEquals("Made up work", work.name)
    assertEquals("The name made up work is already used.", filters.create("made up work").problem)
    assertEquals(listOf("Personal", "Made up work"), filters.observe().first().map { it.name })
    val uids = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT uid FROM todo_filters").map { it["uid"] }
    assertTrue(uids.all { !it.isNullOrEmpty() })
    assertNotEquals(uids[0], uids[1])
  }

  @Test
  fun filing_removing_and_restoring_keep_an_items_place() = runBlocking {
    val work = filters.create("Made up work").filter!!
    val item = repo.add(Item(0, ItemKind.Task, "Made up report", today))

    assertTrue(filters.file(item, work.id))
    assertEquals(work.id, repo.find(item.id)!!.filterId)

    assertTrue(filters.remove(work.id))
    assertTrue(filters.observe().first().none { it.id == work.id })
    assertEquals(work.id, repo.find(item.id)!!.filterId)
    assertEquals(0, db.tombstones().forTable("todo_filters").size)

    filters.restore(work.id)
    assertTrue(filters.observe().first().any { it.id == work.id })

    filters.file(item, null)
    assertNull(repo.find(item.id)!!.filterId)
  }

  @Test
  fun a_snapshot_and_restore_keep_the_filter() = runBlocking {
    val work = filters.create("Made up work").filter!!
    val item = repo.add(Item(0, ItemKind.Task, "Made up report", today, filterId = work.id))
    val before = repo.snapshot(item.id)!!

    repo.reschedule(item.id, today.plusDays(1))
    repo.restore(before)

    assertEquals(work.id, repo.find(item.id)!!.filterId)
    assertEquals(today, repo.find(item.id)!!.dueDate)
  }
}
