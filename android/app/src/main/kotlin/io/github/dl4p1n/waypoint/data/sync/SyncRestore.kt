package io.github.dl4p1n.waypoint.data.sync

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Stamping every row at once, for turning sync on and for the restore rule (docs/sync-design.md 2.9). A restore of
 * the phone's own backup (Settings, Backup) is the user's "put everything back as it was", as on the PC: every row
 * the backup holds is stamped fresh, so it wins on every device, and what was here before but isn't in the backup is
 * deleted everywhere.
 */
object SyncRestore {
  /** What sync knew just before a restore: the clock, and every live record with its birth stamp. */
  data class Before(val clock: RoomSyncStore.Clock, val live: Map<Pair<String, String>, String>)

  fun before(sql: SupportSQLiteDatabase): Before? {
    val clock = RoomSyncStore.clock(sql) ?: return null
    val live = HashMap<Pair<String, String>, String>()
    sql.query("SELECT table_name, uid, born FROM sync_rows WHERE gone IS NULL").use { c -> while (c.moveToNext()) live[c.getString(0) to c.getString(1)] = c.getString(2) }
    return Before(clock, live)
  }

  /**
   * After the backup's tables are in, inside the same transaction: the clock keeps this device's id, moves on past
   * both clocks, and takes a new epoch; every restored row gets one fresh stamp; and records that were live before
   * and aren't now are deleted. When sync was off before the restore, the backup's sync tables are emptied. The
   * caller resets the peers' cursors once it's committed.
   */
  fun after(sql: SupportSQLiteDatabase, schema: SyncSchema, before: Before?, nowMs: Long) {
    if (before == null) {
      for (table in listOf("sync_clock", "sync_rows", "sync_fields", "sync_held")) sql.execSQL("DELETE FROM `$table`")
      SyncTriggers.drop(sql)
      return
    }
    val backup = RoomSyncStore.clock(sql)
    val wall = maxOf(before.clock.wall, backup?.wall ?: 0L)
    val seq = maxOf(before.clock.seq, backup?.seq ?: 0L)
    sql.execSQL("DELETE FROM sync_clock")
    sql.execSQL(
      "INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, ?, ?, 1, ?)",
      arrayOf<Any?>(before.clock.device, wall, if (wall == before.clock.wall) before.clock.counter else backup!!.counter, seq, RoomSyncStore.newEpoch()),
    )
    val stamp = RoomSyncStore.nextStamp(sql, nowMs)
    val live = stampAll(sql, schema, stamp)
    var next = RoomSyncStore.clock(sql)!!.seq
    for ((key, born) in before.live) {
      if (key in live) continue
      sql.execSQL(
        "INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES (?, ?, ?, ?, ?, ?, NULL)",
        arrayOf<Any?>(key.first, key.second, born, stamp, stamp, ++next),
      )
      sql.execSQL("DELETE FROM sync_fields WHERE table_name = ? AND uid = ?", arrayOf<Any?>(key.first, key.second))
    }
    sql.execSQL("UPDATE sync_clock SET seq = ?, applying = 0", arrayOf<Any?>(next))
    SyncTriggers.install(sql, schema)
  }

  /**
   * Gives every row of every synced phone table, and every record held whole, the one [stamp] as its birth, keeps only
   * held values in sync_fields (with that stamp), and marks deleted what sync_rows has live but no table holds. A
   * canceled To do item is sent as deleted, with its History. Returns the live records.
   */
  fun stampAll(sql: SupportSQLiteDatabase, schema: SyncSchema, stamp: String): Set<Pair<String, String>> {
    var seq = RoomSyncStore.clock(sql)!!.seq
    val live = LinkedHashMap<Pair<String, String>, Boolean>()
    for (target in SyncTriggers.targets(schema) { SyncTriggers.columnsOf(sql, it) }) {
      val gone =
        when (target.phoneTable) {
          "items" -> "canceled = 1"
          "item_history" -> "item_id IN (SELECT id FROM items WHERE canceled = 1)"
          else -> "0"
        }
      sql.query("SELECT uid, $gone FROM `${target.phoneTable}` WHERE uid <> '' ORDER BY id").use { c ->
        while (c.moveToNext()) live[target.syncTable to c.getString(0)] = c.getInt(1) == 1
      }
    }
    val held = ArrayList<SyncRecord>()
    sql.query("SELECT record FROM sync_held WHERE waiting_for IS NULL").use { c -> while (c.moveToNext()) held += SyncJson.parse(c.getString(0)) }
    for (r in held) {
      val fresh = r.copy(born = stamp, groups = r.groups.mapValues { SyncGroup(stamp, null, it.value.value) })
      sql.execSQL("UPDATE sync_held SET record = ? WHERE table_name = ? AND uid = ?", arrayOf<Any?>(SyncJson.text(fresh), r.table, r.uid))
      live[r.table to r.uid] = false
    }
    val known = ArrayList<Pair<String, String>>()
    sql.query("SELECT table_name, uid FROM sync_rows WHERE gone IS NULL").use { c -> while (c.moveToNext()) known += c.getString(0) to c.getString(1) }
    for (key in known) {
      if (key in live) continue
      sql.execSQL("UPDATE sync_rows SET gone = ?, hlc = ?, seq = ?, via = NULL WHERE table_name = ? AND uid = ?", arrayOf<Any?>(stamp, stamp, ++seq, key.first, key.second))
    }
    for ((key, gone) in live) {
      sql.execSQL(
        "INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES (?, ?, ?, ?, ?, ?, NULL)",
        arrayOf<Any?>(key.first, key.second, stamp, stamp, if (gone) stamp else null, ++seq),
      )
    }
    sql.execSQL("DELETE FROM sync_fields WHERE held IS NULL")
    sql.execSQL("UPDATE sync_fields SET stamp = ?, base = NULL", arrayOf<Any?>(stamp))
    sql.execSQL("UPDATE sync_clock SET seq = ?", arrayOf<Any?>(seq))
    return live.keys
  }
}
