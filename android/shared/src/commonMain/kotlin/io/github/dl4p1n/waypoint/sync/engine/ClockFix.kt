package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.Hlc
import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.Stamp

/**
 * A phone whose clock was set ahead and then put right (docs/design/sync-design.md 2.8). Its clock row stays where the
 * wrong clock left it (a local change takes max(wall, now)), so every change it makes is stamped days ahead, and the PC
 * refuses them all with `clocks` until real time catches up. Once the clock row is more than a day past now
 * ([Hlc.ownClockAhead]), this puts it back to now and stamps again, from there, every stamp of this phone's that is
 * still past now, in the order they had. Each record that changes gets a new change number with no via, so it's
 * sent again whoever sent it last. Done once: afterwards the clock isn't ahead any more.
 */
object ClockFix {
  /** Runs inside the caller's write. Returns whether the clock was ahead and has been put back. */
  suspend fun restampAhead(sql: SyncSql, nowMs: Long): Boolean {
    val clock = RoomSyncStore.clock(sql) ?: return false
    if (!Hlc.ownClockAhead(HlcClock(clock.wall, clock.counter), nowMs)) return false

    // This phone's stamps (and the merge's, made from them) that are still past now. One more than a day ahead is this
    // phone's too, whatever id it carries: a merge refuses those, so it was made here, under the id this phone had
    // before it was removed and paired again.
    fun stale(stamp: String?): Boolean {
      val s = Stamp.parse(stamp) ?: return false
      return s.wall > nowMs && (s.device == clock.device || s.device == Stamp.MERGE_DEVICE || Hlc.ahead(stamp!!, nowMs))
    }

    val rows = sql.rows("SELECT table_name, uid, born, hlc, gone FROM sync_rows")
    val fields = sql.rows("SELECT table_name, uid, grp, stamp, base FROM sync_fields")
    val all = rows.flatMap { listOf(it["born"], it["hlc"], it["gone"]) } + fields.flatMap { listOf(it["stamp"], it["base"]) }
    val stamps = all.filterIsInstance<String>().filter { Stamp.parse(it) != null }

    // The clock starts again at now, past anything kept from another device.
    var next = HlcClock(nowMs, 0)
    stamps.filterNot(::stale).maxOrNull()?.let { next = next.receive(it, nowMs) }
    val renamed = LinkedHashMap<String, String>()
    for (old in stamps.filter(::stale).distinct().sorted()) {
      val (after, stamp) = next.tick(nowMs, clock.device)
      next = after
      renamed[old] = stamp
    }
    fun moved(stamp: Any?): String? = (stamp as String?)?.let { renamed[it] ?: it }

    val touched = LinkedHashSet<Pair<String, String>>()
    for (row in rows) if (stale(row["born"] as String?) || stale(row["hlc"] as String?) || stale(row["gone"] as String?)) touched += row.key()
    for (field in fields) if (stale(field["stamp"] as String?) || stale(field["base"] as String?)) touched += field.key()

    var seq = clock.seq
    for (row in rows) {
      val key = row.key()
      if (key !in touched) continue
      seq++
      sql.exec(
        "UPDATE sync_rows SET born = ?, hlc = ?, gone = ?, seq = ?, via = NULL WHERE table_name = ? AND uid = ?",
        moved(row["born"]),
        moved(row["hlc"]),
        moved(row["gone"]),
        seq,
        key.first,
        key.second,
      )
    }
    for (field in fields) {
      if (!stale(field["stamp"] as String?) && !stale(field["base"] as String?)) continue
      sql.exec(
        "UPDATE sync_fields SET stamp = ?, base = ? WHERE table_name = ? AND uid = ? AND grp = ?",
        moved(field["stamp"]),
        moved(field["base"]),
        field["table_name"],
        field["uid"],
        field["grp"],
      )
    }
    sql.exec("UPDATE sync_clock SET wall = ?, counter = ?, seq = ?", next.wall, next.counter, seq)
    return true
  }

  private fun Map<String, Any?>.key(): Pair<String, String> = (this["table_name"] as String) to (this["uid"] as String)
}
