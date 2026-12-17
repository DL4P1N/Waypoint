package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * The change log's triggers on every table in Sync.TABLES (docs/design/sync-design.md 1.6), on the SQLite the iPhone bundles:
 * a birth with the uid given and with it left empty, a group's update, a delete, and nothing at all while another
 * device's changes are applied. Reminders travel inside their item, so theirs stamp the item's schedule group.
 */
class SyncTriggerDbTest {
  private val schema get() = VectorSchema.schema
  private var rows = 0

  private fun withSync(block: suspend (WaypointDatabase) -> Unit) =
    SyncDbTesting.withDatabase { db ->
      SyncDbTesting.turnOn(db, "77d0e1aa", 1796745900000)
      block(db)
    }

  private suspend fun WaypointDatabase.targets() = write { sql -> SyncTriggers.targets(schema) { SyncTriggers.columnsOf(sql, it) } }.associateBy { it.phoneTable }

  @Test
  fun every_synced_table_has_its_triggers() = withSync { db ->
    val logged = db.targets().keys + schema.tables.flatMap { t -> t.embedded.filter { it.androidParentKey != null }.map { it.name } }
    assertEquals(Sync.TABLES.toSet(), logged, "Sync.TABLES each log their changes")
  }

  @Test
  fun a_row_is_born_with_its_uid_given_or_left_empty() = withSync { db ->
    for ((i, target) in db.targets().values.withIndex()) {
      val given = "9f000000-0000-4000-8000-${i.toString().padStart(12, '0')}"
      db.insert(target.phoneTable, mapOf("uid" to given))
      val born = db.syncRow(target.syncTable, given)
      assertNotNull(born, "${target.phoneTable}: born with its uid")
      assertEquals(born["born"], born["hlc"], "${target.phoneTable}: born = hlc")
      assertNull(born["gone"], "${target.phoneTable}: live")
      assertTrue(born["born"]!!.endsWith("-77d0e1aa"), "${target.phoneTable}: born with this phone's stamp")

      val id = db.insert(target.phoneTable, mapOf("uid" to ""))
      val uid = db.one("SELECT uid FROM `${target.phoneTable}` WHERE id = $id")!!
      assertNotEquals("", uid)
      val late = db.syncRow(target.syncTable, uid)
      assertNotNull(late, "${target.phoneTable}: born once the uid is made")
      assertTrue(late["seq"]!!.toLong() > born["seq"]!!.toLong(), "${target.phoneTable}: a later change number")
    }
  }

  @Test
  fun an_update_stamps_its_group_and_a_delete_marks_it_gone() = withSync { db ->
    for ((i, target) in db.targets().values.withIndex()) {
      val uid = "9e000000-0000-4000-8000-${i.toString().padStart(12, '0')}"
      db.insert(target.phoneTable, mapOf("uid" to uid))
      val born = db.syncRow(target.syncTable, uid)!!
      val (group, column) = db.textColumn(target)
      db.exec("UPDATE `${target.phoneTable}` SET `$column` = 'Made up change' WHERE uid = ?", uid)
      val field = db.one("SELECT stamp FROM sync_fields WHERE table_name = '${target.syncTable}' AND uid = '$uid' AND grp = '$group'")
      assertNotNull(field, "${target.phoneTable}: $group stamped")
      assertTrue(field > born["born"]!!, "${target.phoneTable}: stamped after its birth")
      assertEquals(field, db.syncRow(target.syncTable, uid)!!["hlc"], "${target.phoneTable}: hlc moves")
      val others = db.one("SELECT count(*) FROM sync_fields WHERE table_name = '${target.syncTable}' AND uid = '$uid' AND grp <> '$group'")
      assertEquals("0", others, "${target.phoneTable}: only that group")

      db.exec("DELETE FROM `${target.phoneTable}` WHERE uid = ?", uid)
      assertNotNull(db.syncRow(target.syncTable, uid)!!["gone"], "${target.phoneTable}: deleted")
    }
  }

  @Test
  fun nothing_is_logged_while_another_devices_changes_are_applied() = withSync { db ->
    db.exec("UPDATE sync_clock SET applying = 1")
    val before = db.one("SELECT seq || '/' || wall || '/' || counter FROM sync_clock")
    for ((i, target) in db.targets().values.withIndex()) {
      val uid = "9d000000-0000-4000-8000-${i.toString().padStart(12, '0')}"
      db.insert(target.phoneTable, mapOf("uid" to uid))
      db.insert(target.phoneTable, mapOf("uid" to ""))
      val (_, column) = db.textColumn(target)
      db.exec("UPDATE `${target.phoneTable}` SET `$column` = 'Made up change' WHERE uid = ?", uid)
      db.exec("DELETE FROM `${target.phoneTable}` WHERE uid = ?", uid)
    }
    val itemId = db.insert("items", mapOf("uid" to "9d000000-0000-4000-8000-0000000000aa"))
    db.insert("reminders", mapOf("item_id" to itemId, "remind_at" to "2026-12-09T09:00:00"))
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows"), "No change logged")
    assertEquals("0", db.one("SELECT count(*) FROM sync_fields"), "No group stamped")
    assertEquals(before, db.one("SELECT seq || '/' || wall || '/' || counter FROM sync_clock"), "The clock didn't move")
  }

  @Test
  fun a_reminder_stamps_its_items_schedule_and_one_that_came_back_stamps_nothing() = withSync { db ->
    val item = "9c000000-0000-4000-8000-000000000001"
    val itemId = db.insert("items", mapOf("uid" to item))
    suspend fun schedule() = db.one("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'schedule'")
    assertNull(schedule())
    val reminder = db.insert("reminders", mapOf("item_id" to itemId, "remind_at" to "2026-12-09T09:00:00"))
    val first = schedule()
    assertNotNull(first, "born")
    db.exec("UPDATE reminders SET remind_at = '2026-12-09T09:15:00' WHERE id = $reminder")
    val second = schedule()
    assertTrue(second!! > first, "moved")
    db.exec("DELETE FROM reminders WHERE id = $reminder")
    val third = schedule()
    assertTrue(third!! > second, "deleted")
    db.insert("reminders", mapOf("item_id" to itemId, "remind_at" to "2026-12-09T10:00:00", "came_back" to 1))
    assertEquals(third, schedule(), "A card that came back is this phone's own")
  }

  @Test
  fun a_change_written_with_its_own_conflict_clause_is_still_logged() = withSync { db ->
    // Room's @Update writes UPDATE OR ABORT and @Insert writes INSERT OR ABORT, and SQLite hands that clause to every
    // statement in the triggers it fires, so the triggers can't lean on OR IGNORE or OR REPLACE of their own.
    val item = "9c000000-0000-4000-8000-000000000001"
    db.insert("items", mapOf("uid" to item))
    db.exec("UPDATE OR ABORT items SET title = 'Made up first change' WHERE uid = ?", item)
    val first = db.one("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'text'")
    db.exec("UPDATE OR ABORT items SET title = 'Made up second change' WHERE uid = ?", item)
    val second = db.one("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'text'")
    assertNotNull(first)
    assertTrue(second!! > first, "the group is stamped again")
    assertEquals(null, db.one("SELECT base FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'text'"), "its base is kept, as the change was this device's")
    assertEquals(second, db.syncRow("items", item)!!["hlc"])

    db.exec("UPDATE OR ABORT items SET canceled = 1 WHERE uid = ?", item)
    assertNotNull(db.syncRow("items", item)!!["gone"], "Delete is logged")
    db.exec("UPDATE OR ABORT items SET canceled = 0 WHERE uid = ?", item)
    assertNull(db.syncRow("items", item)!!["gone"], "Undo is logged")
  }

  @Test
  fun delete_on_to_do_is_sent_as_deleted_and_undo_brings_it_back() = withSync { db ->
    val item = "9b000000-0000-4000-8000-000000000001"
    val history = "9b000000-0000-4000-8000-000000000002"
    val itemId = db.insert("items", mapOf("uid" to item))
    db.insert("item_history", mapOf("uid" to history, "item_id" to itemId, "action" to "Done"))
    db.exec("UPDATE items SET done = 1, canceled = 1 WHERE id = $itemId")
    val gone = db.syncRow("items", item)!!["gone"]
    assertNotNull(gone, "Delete sends the item as deleted")
    assertEquals(gone, db.syncRow("item_history", history)!!["gone"], "with its History")
    val line = db.insert("item_history", mapOf("uid" to "9b000000-0000-4000-8000-000000000003", "item_id" to itemId, "action" to "Canceled", "hidden" to 1))
    assertNotNull(db.syncRow("item_history", db.one("SELECT uid FROM item_history WHERE id = $line")!!)!!["gone"], "A History line made after the delete is born deleted")
    db.exec("UPDATE item_history SET hidden = 1 WHERE uid = '$history'")
    assertEquals(gone, db.syncRow("item_history", history)!!["gone"], "Hiding the History of a deleted item logs nothing new")

    db.exec("UPDATE item_history SET hidden = 0 WHERE uid = '$history'")
    db.exec("UPDATE items SET done = 0, canceled = 0 WHERE id = $itemId")
    assertNull(db.syncRow("items", item)!!["gone"], "Undo brings the item back")
    assertNull(db.syncRow("item_history", history)!!["gone"], "and its History")
    val stamped = db.one("SELECT count(*) FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND stamp > '$gone'")!!.toInt()
    assertTrue(stamped >= 4, "Every group of the item is stamped after the delete")
  }

  /** A text column of the table's first group that has one, with the group, that isn't a reference. */
  private suspend fun WaypointDatabase.textColumn(target: SyncTriggers.Target): Pair<String, String> {
    val types = columns(target.phoneTable)
    for ((group, cols) in target.groups) for (c in cols) if (types[c]?.first == "TEXT" && !c.endsWith("_id") && c != "reminders") return group to c
    error("${target.phoneTable} has no text column")
  }

  /** column -> (type, not null) */
  private suspend fun WaypointDatabase.columns(table: String): Map<String, Pair<String, Boolean>> =
    write { it.rows("PRAGMA table_info(`$table`)") }.associate { (it["name"] as String) to ((it["type"] as String) to (it["notnull"] == 1L)) }

  /** Inserts a row with [values], and a blank of its type in every other column that needs a value. */
  private suspend fun WaypointDatabase.insert(table: String, values: Map<String, Any?>): Long {
    val all = LinkedHashMap<String, Any?>()
    for ((name, info) in columns(table)) if (name != "id" && info.second) all[name] = if (info.first == "INTEGER") 0 else ""
    if ("changed_at" in all) all["changed_at"] = ""
    if ("queue" in all) all["queue"] = "[]"
    if ("links" in all) all["links"] = "[]"
    if ("thoughts" in all) all["thoughts"] = "[]"
    // Columns that must be unique on their own get a fresh value for every row the test makes.
    rows++
    if (table == "lists") all["name"] = "Made up list $rows"
    if (table == "dose_taken") all["due_on"] = LocalDate(2026, 1, 1).plus(rows, DateTimeUnit.DAY).toString()
    if (table == "waiting_on") all["item_id"] = rows
    if (table == "repayments") all["import_key"] = "app|made-up-$rows"
    if (table == "calendar_type_rules") all["key"] = "made-up-$rows"
    all.putAll(values)
    val names = all.keys.joinToString(", ") { "`$it`" }
    return write { sql ->
      sql.exec("INSERT INTO `$table` ($names) VALUES (${all.keys.joinToString(", ") { "?" }})", *all.values.toTypedArray())
      sql.text("SELECT last_insert_rowid()")!!.toLong()
    }
  }

  private suspend fun WaypointDatabase.syncRow(table: String, uid: String): Map<String, String?>? =
    write { it.rows("SELECT born, hlc, gone, seq FROM sync_rows WHERE table_name = ? AND uid = ?", table, uid) }.firstOrNull()?.mapValues { it.value?.toString() }
}
