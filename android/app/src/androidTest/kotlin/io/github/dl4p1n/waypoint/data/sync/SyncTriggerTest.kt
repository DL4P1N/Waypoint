package io.github.dl4p1n.waypoint.data.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.sync.engine.SyncTriggers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The change log's triggers on every table in Sync.TABLES (docs/design/sync-design.md 1.6): a birth with the uid given and
 * with it left empty, a group's update, a delete, and nothing at all while another device's changes are applied.
 * Reminders travel inside their item, so theirs stamp the item's schedule group.
 */
class SyncTriggerTest {
  private lateinit var db: WaypointDatabase
  private lateinit var sql: SupportSQLiteDatabase
  private val schema get() = SyncRoomTesting.schema
  private var rows = 0

  @Before
  fun open() {
    db = SyncRoomTesting.memory()
    sql = db.openHelper.writableDatabase
    SyncRoomTesting.turnOn(db, "77d0e1aa", 1796745900000)
  }

  @After fun close() = db.close()

  private fun targets() = sql.withSyncSql { q -> SyncTriggers.targets(schema) { SyncTriggers.columnsOf(q, it) } }.associateBy { it.phoneTable }

  @Test
  fun every_synced_table_has_its_triggers() {
    val logged = targets().keys + schema.tables.flatMap { t -> t.embedded.filter { it.androidParentKey != null }.map { it.name } }
    assertEquals("Sync.TABLES each log their changes", Sync.TABLES.toSet(), logged)
  }

  @Test
  fun a_row_is_born_with_its_uid_given_or_left_empty() {
    for ((i, target) in targets().values.withIndex()) {
      val given = "9f000000-0000-4000-8000-${"%012d".format(i)}"
      insert(target.phoneTable, mapOf("uid" to given))
      val born = syncRow(target.syncTable, given)
      assertNotNull("${target.phoneTable}: born with its uid", born)
      assertEquals("${target.phoneTable}: born = hlc", born!!["born"], born["hlc"])
      assertNull("${target.phoneTable}: live", born["gone"])
      assertTrue("${target.phoneTable}: born with this phone's stamp", born["born"]!!.endsWith("-77d0e1aa"))

      val id = insert(target.phoneTable, mapOf("uid" to ""))
      val uid = one("SELECT uid FROM `${target.phoneTable}` WHERE id = $id")!!
      assertNotEquals("", uid)
      val late = syncRow(target.syncTable, uid)
      assertNotNull("${target.phoneTable}: born once the uid is made", late)
      assertTrue("${target.phoneTable}: a later change number", late!!["seq"]!!.toLong() > born["seq"]!!.toLong())
    }
  }

  @Test
  fun an_update_stamps_its_group_and_a_delete_marks_it_gone() {
    for ((i, target) in targets().values.withIndex()) {
      val uid = "9e000000-0000-4000-8000-${"%012d".format(i)}"
      insert(target.phoneTable, mapOf("uid" to uid))
      val born = syncRow(target.syncTable, uid)!!
      val (group, column) = textColumn(target)
      sql.execSQL("UPDATE `${target.phoneTable}` SET `$column` = 'Made up change' WHERE uid = ?", arrayOf<Any?>(uid))
      val field = one("SELECT stamp FROM sync_fields WHERE table_name = '${target.syncTable}' AND uid = '$uid' AND grp = '$group'")
      assertNotNull("${target.phoneTable}: $group stamped", field)
      assertTrue("${target.phoneTable}: stamped after its birth", field!! > born["born"]!!)
      assertEquals("${target.phoneTable}: hlc moves", field, syncRow(target.syncTable, uid)!!["hlc"])
      val others = one("SELECT count(*) FROM sync_fields WHERE table_name = '${target.syncTable}' AND uid = '$uid' AND grp <> '$group'")
      assertEquals("${target.phoneTable}: only that group", "0", others)

      sql.execSQL("DELETE FROM `${target.phoneTable}` WHERE uid = ?", arrayOf<Any?>(uid))
      assertNotNull("${target.phoneTable}: deleted", syncRow(target.syncTable, uid)!!["gone"])
    }
  }

  @Test
  fun nothing_is_logged_while_another_devices_changes_are_applied() {
    sql.execSQL("UPDATE sync_clock SET applying = 1")
    val before = one("SELECT seq || '/' || wall || '/' || counter FROM sync_clock")
    for ((i, target) in targets().values.withIndex()) {
      val uid = "9d000000-0000-4000-8000-${"%012d".format(i)}"
      insert(target.phoneTable, mapOf("uid" to uid))
      insert(target.phoneTable, mapOf("uid" to ""))
      val (_, column) = textColumn(target)
      sql.execSQL("UPDATE `${target.phoneTable}` SET `$column` = 'Made up change' WHERE uid = ?", arrayOf<Any?>(uid))
      sql.execSQL("DELETE FROM `${target.phoneTable}` WHERE uid = ?", arrayOf<Any?>(uid))
    }
    val itemId = insert("items", mapOf("uid" to "9d000000-0000-4000-8000-0000000000aa"))
    insert("reminders", mapOf("item_id" to itemId, "remind_at" to "2026-12-09T09:00:00"))
    assertEquals("No change logged", "0", one("SELECT count(*) FROM sync_rows"))
    assertEquals("No group stamped", "0", one("SELECT count(*) FROM sync_fields"))
    assertEquals("The clock didn't move", before, one("SELECT seq || '/' || wall || '/' || counter FROM sync_clock"))
  }

  @Test
  fun a_reminder_stamps_its_items_schedule_and_one_that_came_back_stamps_nothing() {
    val item = "9c000000-0000-4000-8000-000000000001"
    val itemId = insert("items", mapOf("uid" to item))
    fun schedule() = one("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'schedule'")
    assertNull(schedule())
    val reminder = insert("reminders", mapOf("item_id" to itemId, "remind_at" to "2026-12-09T09:00:00"))
    val first = schedule()
    assertNotNull("born", first)
    sql.execSQL("UPDATE reminders SET remind_at = '2026-12-09T09:15:00' WHERE id = $reminder")
    val second = schedule()
    assertTrue("moved", second!! > first!!)
    sql.execSQL("DELETE FROM reminders WHERE id = $reminder")
    val third = schedule()
    assertTrue("deleted", third!! > second)
    insert("reminders", mapOf("item_id" to itemId, "remind_at" to "2026-12-09T10:00:00", "came_back" to 1))
    assertEquals("A card that came back is this phone's own", third, schedule())
  }

  @Test
  fun a_change_written_with_its_own_conflict_clause_is_still_logged() {
    // Room's @Update writes UPDATE OR ABORT and @Insert writes INSERT OR ABORT, and SQLite hands that clause to every
    // statement in the triggers it fires, so the triggers can't lean on OR IGNORE or OR REPLACE of their own.
    val item = "9c000000-0000-4000-8000-000000000001"
    insert("items", mapOf("uid" to item))
    sql.execSQL("UPDATE OR ABORT items SET title = 'Made up first change' WHERE uid = ?", arrayOf<Any?>(item))
    val first = one("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'text'")
    sql.execSQL("UPDATE OR ABORT items SET title = 'Made up second change' WHERE uid = ?", arrayOf<Any?>(item))
    val second = one("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'text'")
    assertNotNull(first)
    assertTrue("the group is stamped again", second!! > first!!)
    assertEquals("its base is kept, as the change was this device's", null, one("SELECT base FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND grp = 'text'"))
    assertEquals(second, syncRow("items", item)!!["hlc"])

    sql.execSQL("UPDATE OR ABORT items SET canceled = 1 WHERE uid = ?", arrayOf<Any?>(item))
    assertNotNull("Delete is logged", syncRow("items", item)!!["gone"])
    sql.execSQL("UPDATE OR ABORT items SET canceled = 0 WHERE uid = ?", arrayOf<Any?>(item))
    assertNull("Undo is logged", syncRow("items", item)!!["gone"])
  }

  @Test
  fun delete_on_to_do_is_sent_as_deleted_and_undo_brings_it_back() {
    val item = "9b000000-0000-4000-8000-000000000001"
    val history = "9b000000-0000-4000-8000-000000000002"
    val itemId = insert("items", mapOf("uid" to item))
    insert("item_history", mapOf("uid" to history, "item_id" to itemId, "action" to "Done"))
    sql.execSQL("UPDATE items SET done = 1, canceled = 1 WHERE id = $itemId")
    val gone = syncRow("items", item)!!["gone"]
    assertNotNull("Delete sends the item as deleted", gone)
    assertEquals("with its History", gone, syncRow("item_history", history)!!["gone"])
    val line = insert("item_history", mapOf("uid" to "9b000000-0000-4000-8000-000000000003", "item_id" to itemId, "action" to "Canceled", "hidden" to 1))
    assertNotNull("A History line made after the delete is born deleted", syncRow("item_history", one("SELECT uid FROM item_history WHERE id = $line")!!)!!["gone"])
    sql.execSQL("UPDATE item_history SET hidden = 1 WHERE uid = '$history'")
    assertEquals("Hiding the History of a deleted item logs nothing new", gone, syncRow("item_history", history)!!["gone"])

    sql.execSQL("UPDATE item_history SET hidden = 0 WHERE uid = '$history'")
    sql.execSQL("UPDATE items SET done = 0, canceled = 0 WHERE id = $itemId")
    assertNull("Undo brings the item back", syncRow("items", item)!!["gone"])
    assertNull("and its History", syncRow("item_history", history)!!["gone"])
    val stamped = one("SELECT count(*) FROM sync_fields WHERE table_name = 'items' AND uid = '$item' AND stamp > '$gone'")!!.toInt()
    assertTrue("Every group of the item is stamped after the delete", stamped >= 4)
  }

  /** A text column of the table's first group that has one, with the group, that isn't a reference. */
  private fun textColumn(target: SyncTriggers.Target): Pair<String, String> {
    val types = columns(target.phoneTable)
    for ((group, cols) in target.groups) for (c in cols) if (types[c]?.first == "TEXT" && !c.endsWith("_id") && c != "reminders") return group to c
    error("${target.phoneTable} has no text column")
  }

  /** column -> (type, not null) */
  private fun columns(table: String): Map<String, Pair<String, Boolean>> =
    sql.query("PRAGMA table_info(`$table`)").use { c ->
      buildMap { while (c.moveToNext()) put(c.getString(c.getColumnIndexOrThrow("name")), c.getString(c.getColumnIndexOrThrow("type")) to (c.getInt(c.getColumnIndexOrThrow("notnull")) == 1)) }
    }

  /** Inserts a row with [values], and a blank of its type in every other column that needs a value. */
  private fun insert(table: String, values: Map<String, Any?>): Long {
    val all = LinkedHashMap<String, Any?>()
    for ((name, info) in columns(table)) if (name != "id" && info.second) all[name] = if (info.first == "INTEGER") 0 else ""
    if ("changed_at" in all) all["changed_at"] = ""
    if ("queue" in all) all["queue"] = "[]"
    if ("links" in all) all["links"] = "[]"
    if ("thoughts" in all) all["thoughts"] = "[]"
    // Columns that must be unique on their own get a fresh value for every row the test makes.
    rows++
    if (table == "lists") all["name"] = "Made up list $rows"
    if (table == "dose_taken") all["due_on"] = java.time.LocalDate.of(2026, 1, 1).plusDays(rows.toLong()).toString()
    if (table == "waiting_on") all["item_id"] = rows
    if (table == "repayments") all["import_key"] = "app|made-up-$rows"
    if (table == "calendar_type_rules") all["key"] = "made-up-$rows"
    all.putAll(values)
    val names = all.keys.joinToString(", ") { "`$it`" }
    sql.execSQL("INSERT INTO `$table` ($names) VALUES (${all.keys.joinToString(", ") { "?" }})", all.values.toTypedArray())
    return one("SELECT last_insert_rowid()")!!.toLong()
  }

  private fun syncRow(table: String, uid: String): Map<String, String?>? =
    sql.query("SELECT born, hlc, gone, seq FROM sync_rows WHERE table_name = ? AND uid = ?", arrayOf<Any?>(table, uid)).use { c ->
      if (!c.moveToFirst()) null else mapOf("born" to c.getString(0), "hlc" to c.getString(1), "gone" to c.getString(2), "seq" to c.getString(3))
    }

  private fun one(query: String): String? = sql.query(query).use { if (it.moveToFirst()) it.getString(0) else null }
}
