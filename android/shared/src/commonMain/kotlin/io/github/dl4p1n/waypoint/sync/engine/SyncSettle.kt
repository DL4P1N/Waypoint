package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.Stamp

/**
 * What the app does to a To do item by itself because time passed: a reminder that went off is dropped or comes back
 * later, and a repeating item nobody answered moves on (docs/design/sync-design.md 2.8). Nobody asked for it, so it
 * must not beat a change someone made on another device and this one hasn't heard of yet, such as moving the item to
 * tomorrow. The item's schedule is stamped one tick past the value it was worked out from instead of with the time
 * now: newer than that value everywhere, and older than any change made after it. The PC's SettleQuietly does the same.
 */
object SyncSettle {
  private const val GROUP = "table_name = 'items' AND uid = ? AND grp = 'schedule'"

  /** Runs [block], which writes only the item's schedule and rows of its own (History), in the open transaction. */
  suspend fun <T> quietly(sql: SyncSql, itemId: Long, block: suspend () -> T): T {
    val before = schedule(sql, itemId)
    val result = block()
    val after = before?.let { schedule(sql, itemId) } ?: return result
    if (after.stamp == before.stamp) return result
    val from = Stamp.parse(before.stamp) ?: return result
    val next = HlcClock.bump(from.wall, from.counter + 1)
    val stamp = Stamp.format(next.wall, next.counter, before.device)
    sql.exec("UPDATE sync_fields SET stamp = ? WHERE $GROUP", stamp, before.uid)
    sql.exec(
      "UPDATE sync_rows SET hlc = max(born, (SELECT max(stamp) FROM sync_fields f WHERE f.table_name = 'items' AND f.uid = sync_rows.uid)) " +
        "WHERE table_name = 'items' AND uid = ? AND gone IS NULL",
      before.uid,
    )
    return result
  }

  private class Schedule(val uid: String, val stamp: String, val device: String)

  /** The schedule group's stamp now, or null when sync is off or the item isn't logged as live. */
  private suspend fun schedule(sql: SyncSql, itemId: Long): Schedule? {
    val clock = RoomSyncStore.clock(sql) ?: return null
    val uid = sql.text("SELECT uid FROM items WHERE id = ?", itemId)?.takeIf { it.isNotEmpty() } ?: return null
    val born = sql.text("SELECT born FROM sync_rows WHERE table_name = 'items' AND uid = ? AND gone IS NULL", uid) ?: return null
    return Schedule(uid, sql.text("SELECT stamp FROM sync_fields WHERE $GROUP", uid) ?: born, clock.device)
  }
}
