package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.PairCrypto

/**
 * Stamping every row at once, for turning sync on and for the restore rule (docs/design/sync-design.md 2.9). A restore of
 * the phone's own backup (Settings, Backup) is the user's "put everything back as it was", as on the PC: every row
 * the backup holds is stamped fresh, so it wins on every device. It takes nothing off the other devices: what was here
 * before and isn't in the backup is forgotten by the change log, not sent as deleted, so a device that has it sends it
 * back at the next sync.
 *
 * A phone that isn't paired has no other devices to put back, and may only pair weeks later. A backup restored there
 * that came from a phone that synced keeps its own stamps, so pairing then merges it for what it is: the newer change
 * wins, whichever device has it. That goes for a phone that has synced and isn't paired now, after Stop syncing or
 * once the PC removed it: its change log is still there, but stamping the backup fresh would put it over everything
 * the PC has when the phone pairs again.
 */
object SyncRestore {
  /**
   * Starts the epoch of a change log that came in with a backup on a phone that hasn't paired. Pairing makes a new
   * epoch, so it's only ever there in between. Until then another restore, such as switching back to the copy made
   * first, leaves nothing for the other devices.
   */
  private const val UNPAIRED = "unpaired:"

  /**
   * What sync knew just before a restore: the clock, and what was already deleted ([gone]), since a delete that
   * hadn't reached the PC is still owed to it.
   */
  data class Before(val clock: RoomSyncStore.Clock, val gone: List<Deleted> = emptyList())

  /** A deleted record's sync_rows entry: its birth, newest and delete stamps. */
  data class Deleted(val table: String, val uid: String, val born: String, val hlc: String, val gone: String)

  /**
   * [device] is the id this phone is paired under now ([SyncIdentityFile.pairedDevice]), or null when it isn't paired.
   * Only a change log kept under that id is a paired phone's: one left by Stop syncing, or that came with a backup,
   * is restored over as on a phone that never paired.
   */
  suspend fun before(sql: SyncSql, device: String?): Before? {
    val clock = RoomSyncStore.clock(sql) ?: return null
    // The rows about to go and come in aren't changes made here: logged, an item the backup holds as deleted on this
    // phone would be deleted anew. [after] puts the triggers back.
    SyncTriggers.drop(sql)
    if (clock.epoch.startsWith(UNPAIRED) || device == null || clock.device != device.take(8)) return null
    val gone = sql.rows("SELECT table_name, uid, born, hlc, gone FROM sync_rows WHERE gone IS NOT NULL").map {
      Deleted(it["table_name"] as String, it["uid"] as String, it["born"] as String, it["hlc"] as String, it["gone"] as String)
    }
    return Before(clock, gone)
  }

  /** One sync_rows entry, as read before a restore: its birth and newest stamps, and its delete stamp when it's deleted. */
  data class Logged(val table: String, val uid: String, val born: String, val hlc: String, val gone: String?)

  /**
   * [before] when the data about to be replaced is damaged, read from [sql] by the PC's rule (ReadSyncBeforeRestore):
   * damage is a good reason to restore, so a part that can't be read never stops one. What was read up to the damage
   * is kept. What's missed is only not passed on: a delete made here that hadn't reached the PC is then not sent, so
   * the record stays on the other devices and comes back from them at the next sync. [isDamage] says whether an
   * error is the damage; anything else is thrown on.
   */
  suspend fun beforeDespiteDamage(sql: SyncSql, device: String?, isDamage: (Throwable) -> Boolean): Before? {
    var clock: RoomSyncStore.Clock? = null
    var clockRead = true
    try {
      clock = RoomSyncStore.clock(sql)
    } catch (e: Exception) {
      if (!isDamage(e)) throw e
      clockRead = false
    }
    val logged = ArrayList<Logged>()
    try {
      sql.prepared("SELECT table_name, uid, born, hlc, gone FROM sync_rows") { c ->
        while (c.step()) logged += Logged(c.getText(0), c.getText(1), c.getText(2), c.getText(3), if (c.isNull(4)) null else c.getText(4))
      }
    } catch (e: Exception) {
      if (!isDamage(e)) throw e
    }
    return beforeFromDamaged(device, clock, clockRead, logged)
  }

  /**
   * The same from what was already read: [clock] is sync_clock's row, or null when there is none or, with [clockRead]
   * false, when it couldn't be read. Then the id this phone is paired under stands in, which is also in its identity
   * file, as on the PC; the clock itself starts from the backup's, or from now.
   */
  fun beforeFromDamaged(device: String?, clock: RoomSyncStore.Clock?, clockRead: Boolean, logged: List<Logged>): Before? {
    if (device == null) return null
    val known = clock ?: if (clockRead) return null else RoomSyncStore.Clock(device.take(8), 0L, 0, 0L, "")
    if (known.epoch.startsWith(UNPAIRED) || known.device != device.take(8)) return null
    return Before(known, gone = logged.mapNotNull { row -> row.gone?.let { Deleted(row.table, row.uid, row.born, row.hlc, it) } })
  }

  /**
   * After the backup's tables are in, inside the same transaction: the clock keeps this device's id, moves on past
   * both clocks, and takes a new epoch; and every restored row gets one fresh stamp. A record that was live before and
   * isn't in the backup is not sent as deleted: a restore takes nothing off the other devices. The change log no
   * longer knows it, so the PC sends it back at the next sync. What was already deleted before stays deleted with the
   * stamps it had, when the backup knows nothing of it or only an older delete: the PC may not have heard of the
   * delete yet, and would send its copy back as something new. One the backup holds live comes back everywhere. When
   * this phone hadn't paired before the restore, nothing is stamped: a backup from a phone that synced keeps the
   * stamps it came with, and changes here are logged from then on. The caller resets the peers' cursors once it's
   * committed.
   */
  suspend fun after(sql: SyncSql, schema: SyncSchema, before: Before?, nowMs: Long) {
    dropUnsynced(sql, schema)
    val backup = RoomSyncStore.clock(sql)
    if (before == null) {
      if (backup == null) {
        for (table in listOf("sync_clock", "sync_rows", "sync_fields", "sync_held")) sql.exec("DELETE FROM `$table`")
        SyncTriggers.drop(sql)
        return
      }
      // A device part of its own, so what changes here isn't stamped as the phone's that made the backup.
      sql.exec("UPDATE sync_clock SET device = ?, epoch = ?, applying = 0", PairCrypto.newDeviceId().take(8), UNPAIRED + RoomSyncStore.newEpoch())
      // Every row is offered to whichever PC this phone pairs with.
      sql.exec("UPDATE sync_rows SET via = NULL")
      SyncTriggers.install(sql, schema)
      return
    }
    val wall = maxOf(before.clock.wall, backup?.wall ?: 0L)
    val seq = maxOf(before.clock.seq, backup?.seq ?: 0L)
    sql.exec("DELETE FROM sync_clock")
    sql.exec(
      "INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, ?, ?, 1, ?)",
      before.clock.device,
      wall,
      if (wall == before.clock.wall) before.clock.counter else backup!!.counter,
      seq,
      RoomSyncStore.newEpoch(),
    )
    val stamp = RoomSyncStore.nextStamp(sql, nowMs)
    stampAll(sql, schema, stamp, restored = true)
    var next = RoomSyncStore.clock(sql)!!.seq
    for (row in before.gone) {
      val key = row.table to row.uid
      if (!schema.syncs(row.table, row.uid) || outsideDatabase(schema, key)) continue
      if (sql.rows("SELECT 1 AS there FROM sync_rows WHERE table_name = ? AND uid = ? AND (gone IS NULL OR gone >= ?)", row.table, row.uid, row.gone).isNotEmpty()) continue
      sql.exec("INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES (?, ?, ?, ?, ?, ?, NULL)", row.table, row.uid, row.born, row.hlc, row.gone, ++next)
    }
    sql.exec("UPDATE sync_clock SET seq = ?, applying = 0", next)
    SyncTriggers.install(sql, schema)
  }

  /**
   * Takes out what a backup file holds that doesn't sync (SyncSchema.syncs), such as a preference the phone never
   * keeps: its row, its stamps, and any copy in sync_held, under whichever name it was put there.
   */
  private suspend fun dropUnsynced(sql: SyncSql, schema: SyncSchema) {
    for (table in schema.tables) {
      val uids = table.onlyUids?.toTypedArray() ?: continue
      val unlisted = "uid NOT IN (${uids.joinToString(", ") { "?" }})"
      table.android?.let { sql.exec("DELETE FROM `$it` WHERE $unlisted", *uids) }
      for (log in listOf("sync_rows", "sync_fields", "sync_held")) sql.exec("DELETE FROM $log WHERE table_name = ? AND $unlisted", table.name, *uids)
    }
    for (row in sql.rows("SELECT table_name, uid, record FROM sync_held")) {
      val record = runCatching { SyncJson.parse(row["record"] as String) }.getOrNull() ?: continue
      if (!schema.syncs(record.table, record.uid)) sql.exec("DELETE FROM sync_held WHERE table_name = ? AND uid = ?", row["table_name"], row["uid"])
    }
  }

  /**
   * Delete on a phone cancels the item and marks its sync_rows gone. One that's canceled and still live there was
   * canceled on the PC, which keeps it in History.
   */
  private const val CANCELED_HERE = "canceled = 1 AND uid NOT IN (SELECT uid FROM sync_rows WHERE table_name = 'items' AND gone IS NULL)"

  /** The PC's bank profiles, which no backup holds (PrivatePhoneDb): one that lacks them doesn't mean they were deleted. */
  private fun outsideDatabase(schema: SyncSchema, key: Pair<String, String>): Boolean = key.second in schema.table(key.first)?.androidPrivate.orEmpty()

  /**
   * Gives every row of every synced phone table, and every record held whole, the one [stamp] as its birth, keeps only
   * held values in sync_fields (with that stamp), and marks deleted what sync_rows has live but no table holds. A
   * To do item deleted on this phone is sent as deleted, with its History. Returns the live records.
   *
   * A restore ([restored]) makes no delete of its own. An item deleted on this phone in the backup, and its History,
   * keep the delete the backup's change log has for them, or none, and what that log has live with no row is
   * forgotten.
   */
  suspend fun stampAll(sql: SyncSql, schema: SyncSchema, stamp: String, restored: Boolean = false): Set<Pair<String, String>> {
    var seq = RoomSyncStore.clock(sql)!!.seq
    val live = LinkedHashMap<Pair<String, String>, Boolean>()
    for (target in SyncTriggers.targets(schema) { SyncTriggers.columnsOf(sql, it) }) {
      val gone =
        when (target.phoneTable) {
          "items" -> CANCELED_HERE
          "item_history" -> "item_id IN (SELECT id FROM items WHERE $CANCELED_HERE)"
          else -> "0"
        }
      sql.prepared("SELECT uid, $gone FROM `${target.phoneTable}` WHERE uid <> '' ORDER BY id") { c ->
        while (c.step()) live[target.syncTable to c.getText(0)] = c.getLong(1) == 1L
      }
    }
    val held = sql.rows("SELECT record FROM sync_held WHERE waiting_for IS NULL").map { SyncJson.parse(it["record"] as String) }
    for (r in held) {
      val fresh: SyncRecord = r.copy(born = stamp, groups = r.groups.mapValues { SyncGroup(stamp, null, it.value.value) })
      sql.exec("UPDATE sync_held SET record = ? WHERE table_name = ? AND uid = ?", SyncJson.text(fresh), r.table, r.uid)
      live[r.table to r.uid] = false
    }
    val known = sql.rows("SELECT table_name, uid FROM sync_rows WHERE gone IS NULL").map { it["table_name"] as String to it["uid"] as String }
    for (key in known) {
      if (key in live || outsideDatabase(schema, key)) continue
      if (restored) {
        for (log in listOf("sync_rows", "sync_fields")) sql.exec("DELETE FROM $log WHERE table_name = ? AND uid = ?", key.first, key.second)
        continue
      }
      sql.exec("UPDATE sync_rows SET gone = ?, hlc = ?, seq = ?, via = NULL WHERE table_name = ? AND uid = ?", stamp, stamp, ++seq, key.first, key.second)
    }
    for ((key, gone) in live) {
      if (gone && restored) continue
      sql.exec(
        "INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES (?, ?, ?, ?, ?, ?, NULL)",
        key.first,
        key.second,
        stamp,
        stamp,
        if (gone) stamp else null,
        ++seq,
      )
    }
    sql.exec("DELETE FROM sync_fields WHERE held IS NULL")
    sql.exec("UPDATE sync_fields SET stamp = ?, base = NULL", stamp)
    sql.exec("UPDATE sync_clock SET seq = ?", seq)
    return live.keys
  }
}
