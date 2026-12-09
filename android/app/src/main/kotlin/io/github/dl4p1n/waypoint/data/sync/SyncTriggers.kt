package io.github.dl4p1n.waypoint.data.sync

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The change log's triggers (docs/sync-design.md 1.6), made from sync/schema.json for each phone table. Every one
 * does nothing unless sync is on (sync_clock has its row) and nothing is being applied from another device
 * (applying = 0), so a phone that never pairs logs nothing, and a merge never logs its own writes.
 *
 * - A new row (once it has its uid) is born: sync_rows with born = hlc = a new stamp. A row made again with a uid
 *   that's known (an Undo) is born again: its delete is forgotten and every group is stamped, so it comes back on
 *   the other device too.
 * - An update stamps each group with a changed column, with its base: the old base if the group's last stamp was
 *   this device's, otherwise that last stamp.
 * - A delete marks the record gone. Delete on To do only cancels the item here, so the phone can Undo it, but it's
 *   sent as a real delete (coordinator decision 1): canceled going 0 to 1 marks the item and its History gone, and
 *   back to 0 brings them back.
 * - A reminder row stamps its item's schedule group, since reminders travel inside it. A reminder that came back
 *   (came_back = 1) is this phone's own and stamps nothing.
 */
object SyncTriggers {
  const val PREFIX = "sync_log_"

  private const val NOW = "(CAST(strftime('%s','now') AS INTEGER) * 1000 + CAST(substr(strftime('%f','now'), 4) AS INTEGER))"
  private const val ON = "(SELECT applying FROM sync_clock) = 0"
  private const val STAMP = "(SELECT printf('%013d-%04x-%s', wall, counter, device) FROM sync_clock)"
  private const val SEQ = "(SELECT seq FROM sync_clock)"
  private const val TICK =
    "UPDATE sync_clock SET counter = CASE WHEN $NOW > wall THEN 0 ELSE counter + 1 END, wall = max(wall, $NOW), seq = seq + 1; " +
      "UPDATE sync_clock SET wall = wall + 1, counter = 0 WHERE counter > 65535;"

  /** One phone table's part of a synced table: its sync name and each group's columns there. */
  class Target(val phoneTable: String, val syncTable: String, val groups: Map<String, List<String>>)

  /** Every phone table that holds synced records, with its groups' columns, from the schema and the real columns. */
  fun targets(schema: SyncSchema, columnsOf: (String) -> Set<String>): List<Target> {
    val out = ArrayList<Target>()
    for (table in schema.tables) {
      table.android?.let { phone ->
        val columns = columnsOf(phone)
        val groups = table.groups.associate { g -> g.name to g.fields.filter { it.embedded == null }.mapNotNull { it.androidColumn }.filter { it in columns } }.filterValues { it.isNotEmpty() }
        out += Target(phone, table.name, groups)
      }
      for (route in table.androidRoutes) {
        val columns = columnsOf(route.table)
        val groups = table.groups.associate { g -> g.name to g.fields.mapNotNull { route.columns[it.name] }.filter { it in columns } }.filterValues { it.isNotEmpty() }
        out += Target(route.table, table.name, groups)
      }
    }
    return out
  }

  /** Every trigger's SQL, by name. */
  fun sql(schema: SyncSchema, columnsOf: (String) -> Set<String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (t in targets(schema, columnsOf)) out.putAll(forTable(t))
    for (table in schema.tables) for (e in table.embedded) {
      val key = e.androidParentKey ?: continue
      val parent = table.android ?: continue
      val group = table.groups.first { g -> g.fields.any { it.embedded == e.name } }.name
      out.putAll(forEmbedded(e, key, parent, table.name, group))
    }
    return out
  }

  /** Puts the triggers in place, dropping any old sync_log_ trigger first, in the open transaction or write. */
  fun install(db: SupportSQLiteDatabase, schema: SyncSchema) {
    drop(db)
    val triggers = sql(schema) { table -> columnsOf(db, table) }
    for ((_, sql) in triggers) db.execSQL(sql)
  }

  fun drop(db: SupportSQLiteDatabase) {
    val names = ArrayList<String>()
    db.query("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE '$PREFIX%'").use { c -> while (c.moveToNext()) names += c.getString(0) }
    for (name in names) db.execSQL("DROP TRIGGER IF EXISTS `$name`")
  }

  fun columnsOf(db: SupportSQLiteDatabase, table: String): Set<String> =
    db.query("PRAGMA table_info(`$table`)").use { c ->
      val out = HashSet<String>()
      val name = c.getColumnIndex("name")
      while (c.moveToNext()) out += c.getString(name)
      out
    }

  private fun last(s: String, uid: String, grp: String) =
    "COALESCE((SELECT stamp FROM sync_fields WHERE table_name = '$s' AND uid = $uid AND grp = $grp), (SELECT born FROM sync_rows WHERE table_name = '$s' AND uid = $uid))"

  private fun base(s: String, uid: String, grp: String) =
    "CASE WHEN substr(${last(s, uid, grp)}, 20) = (SELECT device FROM sync_clock) " +
      "THEN (SELECT base FROM sync_fields WHERE table_name = '$s' AND uid = $uid AND grp = $grp) ELSE ${last(s, uid, grp)} END"

  private fun held(s: String, uid: String, grp: String) = "(SELECT held FROM sync_fields WHERE table_name = '$s' AND uid = $uid AND grp = $grp)"

  /**
   * Stamps a group: its row in sync_fields moves to the new stamp with its base, or is made. No statement in a
   * trigger has a conflict clause of its own, since the statement that fired it overrides one, and Room's @Update
   * fires with UPDATE OR ABORT, so a replace or an ignore there would abort on a row that's already there.
   */
  private fun stampGroup(s: String, uid: String, grp: String, condition: String): String {
    val row = "table_name = '$s' AND uid = $uid AND grp = '$grp'"
    return "UPDATE sync_fields SET base = CASE WHEN substr(stamp, 20) = (SELECT device FROM sync_clock) THEN base ELSE stamp END, " +
      "stamp = $STAMP WHERE $row AND ($condition); " +
      "INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) " +
      "SELECT '$s', $uid, '$grp', $STAMP, ${base(s, uid, "'$grp'")}, ${held(s, uid, "'$grp'")} " +
      "WHERE ($condition) AND NOT EXISTS (SELECT 1 FROM sync_fields WHERE $row);"
  }

  /** Makes a record's sync_rows row when it has none (see [stampGroup] for why it's written this way). */
  private fun bornIfNew(s: String, uid: String) =
    "INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) SELECT '$s', $uid, $STAMP, $STAMP, NULL, $SEQ, NULL " +
      "WHERE NOT EXISTS (SELECT 1 FROM sync_rows WHERE table_name = '$s' AND uid = $uid);"

  private fun goneOf(s: String, uid: String) = "(SELECT gone FROM sync_rows WHERE table_name = '$s' AND uid = $uid)"

  private fun forTable(t: Target): Map<String, String> {
    val s = t.syncTable
    val p = t.phoneTable
    val name = "$PREFIX${p}"
    val changed = t.groups.mapValues { (_, cols) -> cols.joinToString(" OR ") { "OLD.`$it` IS NOT NEW.`$it`" } }
    val anyChange = changed.values.joinToString(" OR ") { "($it)" }
    val known = "EXISTS (SELECT 1 FROM sync_rows WHERE table_name = '$s' AND uid = NEW.uid)"
    // A History row made for an item that's deleted (its own Canceled line) is born deleted with it.
    val bornGone =
      when {
        p == "items" -> "CASE WHEN NEW.canceled = 1 THEN $STAMP END"
        p == "item_history" -> "CASE WHEN ${goneOf("items", "(SELECT uid FROM items WHERE id = NEW.item_id)")} IS NOT NULL THEN $STAMP END"
        else -> "NULL"
      }
    val birth =
      TICK +
        t.groups.keys.joinToString("") { stampGroup(s, "NEW.uid", it, known) } +
        "UPDATE sync_rows SET hlc = $STAMP, gone = $bornGone, seq = $SEQ, via = NULL WHERE table_name = '$s' AND uid = NEW.uid; " +
        "INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) SELECT '$s', NEW.uid, $STAMP, $STAMP, $bornGone, $SEQ, NULL " +
        "WHERE NOT EXISTS (SELECT 1 FROM sync_rows WHERE table_name = '$s' AND uid = NEW.uid);"
    // When a row comes back from a delete, every group is stamped, so it's brought back whole on the other device.
    val reviving = "${goneOf(s, "NEW.uid")} IS NOT NULL"
    val change =
      TICK +
        bornIfNew(s, "NEW.uid") +
        changed.entries.joinToString("") { (grp, cond) -> stampGroup(s, "NEW.uid", grp, "($cond) OR $reviving") } +
        "UPDATE sync_rows SET hlc = $STAMP, seq = $SEQ, via = NULL, gone = NULL WHERE table_name = '$s' AND uid = NEW.uid;"
    val gate =
      when (p) {
        "items" -> " AND NEW.canceled = 0 AND (OLD.canceled = 1 OR $anyChange)"
        "item_history" -> " AND ($anyChange) AND (${goneOf(s, "NEW.uid")} IS NULL OR (OLD.hidden = 1 AND NEW.hidden = 0))"
        else -> " AND ($anyChange)"
      }
    val out = LinkedHashMap<String, String>()
    out["${name}_insert"] = "CREATE TRIGGER `${name}_insert` AFTER INSERT ON `$p` WHEN NEW.uid <> '' AND $ON BEGIN $birth END"
    out["${name}_uid"] = "CREATE TRIGGER `${name}_uid` AFTER UPDATE ON `$p` WHEN OLD.uid = '' AND NEW.uid <> '' AND $ON BEGIN $birth END"
    out["${name}_update"] = "CREATE TRIGGER `${name}_update` AFTER UPDATE ON `$p` WHEN OLD.uid <> '' AND NEW.uid <> '' AND $ON$gate BEGIN $change END"
    out["${name}_delete"] =
      "CREATE TRIGGER `${name}_delete` AFTER DELETE ON `$p` WHEN OLD.uid <> '' AND $ON BEGIN $TICK " +
        "UPDATE sync_rows SET gone = $STAMP, hlc = $STAMP, seq = $SEQ, via = NULL WHERE table_name = '$s' AND uid = OLD.uid AND gone IS NULL; END"
    if (p == "items") {
      // Delete on To do: the item is canceled here, and sent as deleted, with its History.
      out["${name}_cancel"] =
        "CREATE TRIGGER `${name}_cancel` AFTER UPDATE ON `items` WHEN OLD.uid <> '' AND OLD.canceled = 0 AND NEW.canceled = 1 AND $ON BEGIN $TICK " +
          bornIfNew("items", "NEW.uid") +
          "UPDATE sync_rows SET gone = $STAMP, hlc = $STAMP, seq = $SEQ, via = NULL WHERE table_name = 'items' AND uid = NEW.uid; " +
          "UPDATE sync_rows SET gone = $STAMP, hlc = $STAMP, seq = $SEQ, via = NULL WHERE table_name = 'item_history' AND gone IS NULL " +
          "AND uid IN (SELECT uid FROM item_history WHERE item_id = NEW.id); END"
    }
    return out
  }

  private fun forEmbedded(e: SyncTable.Embedded, key: String, parent: String, s: String, group: String): Map<String, String> {
    val local = e.androidLocalRows.keys
    fun ours(row: String) = if (local.isEmpty()) "1" else local.joinToString(" AND ") { "$row.`$it` = 0" }
    fun stamp(row: String, extra: String = "1"): String {
      val uid = "(SELECT uid FROM `$parent` WHERE id = $row.`$key`)"
      val live = "($extra) AND $uid <> '' AND EXISTS (SELECT 1 FROM sync_rows WHERE table_name = '$s' AND uid = $uid AND gone IS NULL)"
      return "${stampGroup(s, uid, group, live)} UPDATE sync_rows SET hlc = $STAMP, seq = $SEQ, via = NULL WHERE ($extra) AND table_name = '$s' AND uid = $uid AND gone IS NULL;"
    }
    val columns = listOf(key) + e.elements.map { it.androidColumn ?: it.name } + local
    val changed = columns.joinToString(" OR ") { "OLD.`$it` IS NOT NEW.`$it`" }
    val name = "$PREFIX${e.name}"
    return mapOf(
      "${name}_insert" to "CREATE TRIGGER `${name}_insert` AFTER INSERT ON `${e.name}` WHEN $ON AND ${ours("NEW")} BEGIN $TICK ${stamp("NEW")} END",
      "${name}_update" to
        "CREATE TRIGGER `${name}_update` AFTER UPDATE ON `${e.name}` WHEN $ON AND ($changed) AND ((${ours("NEW")}) OR (${ours("OLD")})) " +
          "BEGIN $TICK ${stamp("NEW")} ${stamp("OLD", "OLD.`$key` IS NOT NEW.`$key`")} END",
      "${name}_delete" to "CREATE TRIGGER `${name}_delete` AFTER DELETE ON `${e.name}` WHEN $ON AND ${ours("OLD")} BEGIN $TICK ${stamp("OLD")} END",
    )
  }
}
