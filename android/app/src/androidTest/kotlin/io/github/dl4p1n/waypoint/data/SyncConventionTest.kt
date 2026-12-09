package io.github.dl4p1n.waypoint.data

import android.database.SQLException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The sync rules every table follows (see Sync), checked on the real schema, so a new table can't miss them. */
@RunWith(AndroidJUnit4::class)
class SyncConventionTest {
  private lateinit var db: WaypointDatabase
  private val sql: SupportSQLiteDatabase get() = db.openHelper.writableDatabase
  private val uuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After fun close() = db.close()

  private fun rows(query: String) = MigrationTesting.rows(sql, query)

  private fun one(query: String) = rows(query).single()

  @Test
  fun every_data_table_has_a_uid_a_change_time_and_the_triggers() {
    val internal = setOf("android_metadata", "room_master_table", "sqlite_sequence", "tombstones")
    val tables =
      rows("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%'")
        .map { it["name"]!! }
        .filter { it !in internal && it !in Sync.LOCAL_ONLY && it !in Sync.BOOKKEEPING }
    assertEquals("Sync.TABLES lists every data table", tables.toSet(), Sync.TABLES.toSet())

    val triggers = rows("SELECT name FROM sqlite_master WHERE type = 'trigger'").map { it["name"]!! }.toSet()
    for (table in tables) {
      val columns = rows("PRAGMA table_info(`$table`)").associate { it["name"]!! to it }
      assertEquals("$table.uid", "1", columns["uid"]?.get("notnull"))
      assertEquals("$table.changed_at", "1", columns["changed_at"]?.get("notnull"))
      val uniqueUid =
        rows("PRAGMA index_list(`$table`)").filter { it["unique"] == "1" }.any { index ->
          rows("PRAGMA index_info(`${index["name"]}`)").map { it["name"] } == listOf("uid")
        }
      assertTrue("$table has a unique index on uid", uniqueUid)
      for (name in listOf("new_uid", "insert", "keep_uid", "fixed_uid", "stamp", "delete")) {
        assertTrue("sync_${table}_$name", "sync_${table}_$name" in triggers)
      }
    }
  }

  @Test
  fun a_new_row_gets_a_uid_and_a_change_time() = runTest {
    val id = db.items().insert(ItemEntity(kind = "Task", title = "Made up errand"))

    val row = one("SELECT uid, changed_at FROM items WHERE id = $id")
    assertTrue(row["uid"]!!, uuid.matches(row["uid"]!!))
    assertTrue(row["changed_at"]!!, row["changed_at"]!!.endsWith("Z"))
  }

  @Test
  fun a_row_made_with_its_own_uid_keeps_it() = runTest {
    val uid = Sync.newUid()
    val id = db.items().insert(ItemEntity(kind = "Task", title = "Made up errand", uid = uid))

    assertEquals(uid, one("SELECT uid FROM items WHERE id = $id")["uid"])
  }

  @Test
  fun an_update_keeps_the_uid_and_stamps_the_time() = runTest {
    val id = db.items().insert(ItemEntity(kind = "Task", title = "Made up errand"))
    val uid = one("SELECT uid FROM items WHERE id = $id")["uid"]
    sql.execSQL("UPDATE items SET changed_at = '2000-01-01T00:00:00.000Z' WHERE id = $id")
    assertEquals("2000-01-01T00:00:00.000Z", one("SELECT changed_at FROM items WHERE id = $id")["changed_at"])

    // The repository builds a fresh entity from an Item, so uid and changedAt come in empty.
    db.items().update(ItemEntity(id = id, kind = "Task", title = "Made up chore"))

    val row = one("SELECT uid, changed_at, title FROM items WHERE id = $id")
    assertEquals(uid, row["uid"])
    assertEquals("Made up chore", row["title"])
    assertNotEquals("2000-01-01T00:00:00.000Z", row["changed_at"])
    assertTrue(row["changed_at"]!!.endsWith("Z"))
  }

  @Test
  fun an_update_that_brings_its_own_change_time_keeps_it() = runTest {
    val id = db.items().insert(ItemEntity(kind = "Task", title = "Made up errand"))

    sql.execSQL("UPDATE items SET title = 'Made up chore', changed_at = '2030-05-06T07:08:09.000Z' WHERE id = $id")

    assertEquals("2030-05-06T07:08:09.000Z", one("SELECT changed_at FROM items WHERE id = $id")["changed_at"])
  }

  @Test
  fun a_uid_never_changes_to_another() = runTest {
    val id = db.items().insert(ItemEntity(kind = "Task", title = "Made up errand"))
    try {
      sql.execSQL("UPDATE items SET uid = '${Sync.newUid()}' WHERE id = $id")
      fail("The uid changed")
    } catch (expected: SQLException) {
      // The trigger stopped it.
    }
  }

  @Test
  fun a_delete_leaves_a_tombstone_and_making_it_again_takes_it_away() = runTest {
    val itemId = db.items().insert(ItemEntity(kind = "Task", title = "Made up errand"))
    val reminderId = db.reminders().insert(ReminderEntity(itemId = itemId, remindAt = "2026-11-02T09:00:00"))
    val reminder = db.reminders().find(reminderId)!!

    db.reminders().delete(reminderId)

    val tombstones = db.tombstones().forTable("reminders")
    assertEquals(listOf(reminder.uid), tombstones.map { it.uid })
    assertTrue(tombstones.single().deletedAt.endsWith("Z"))

    db.reminders().insert(reminder.copy(id = 0))
    assertEquals(emptyList<TombstoneEntity>(), db.tombstones().forTable("reminders"))
  }
}
