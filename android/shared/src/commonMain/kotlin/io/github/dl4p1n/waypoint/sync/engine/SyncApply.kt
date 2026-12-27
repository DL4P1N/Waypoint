package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.HeldRecord
import io.github.dl4p1n.waypoint.data.sync.KnownRecord
import io.github.dl4p1n.waypoint.data.sync.MergeOutcome
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import kotlin.coroutines.cancellation.CancellationException

/** What writing a merge left out: each record's table/uid, with what it waits for, or null when it was skipped. */
data class Applied(val seq: Long, val left: Map<String, String?>)

/**
 * Writes a merge's outcome onto the phone's tables (docs/design/sync-design.md 2.6), each record in its own savepoint, so
 * one record the database won't take never stops the rest. That record waits in sync_held with the merge's result,
 * stamps and all, and is tried again after each merge; [refused] says what it waits for (write:<why>), or null when
 * the failure isn't the record's. One with a value that can't be read is skipped. [log] hears of each by table and
 * uid only, so nothing of the person's reaches it.
 */
class SyncApply(
  private val schema: SyncSchema,
  private val db: PhoneDb,
  private val codec: PhoneCodec,
  private val merger: SyncMerger,
  private val refused: (Throwable) -> String?,
  private val log: (String) -> Unit,
) {
  /** How many records the last [write] wrote a second time. For tests and measuring. */
  var writtenTwice = 0
    private set

  suspend fun write(known: Map<String, KnownRecord>, held: Map<String, HeldRecord>, outcome: MergeOutcome, startSeq: Long): Applied {
    val left = LinkedHashMap<String, String?>()
    while (true) {
      try {
        var seq = startSeq
        db.savepoint { seq = writeAll(known, held, outcome, startSeq, left) }
        return Applied(seq, left)
      } catch (_: FreedNameLeft) {
        // That record is left out from the start this time, so every pass leaves out one more, and this ends.
      }
    }
  }

  /** A record gave up its name and then couldn't be written: everything goes back, so its row keeps the name it had. */
  private class FreedNameLeft : RuntimeException()

  private suspend fun writeAll(known: Map<String, KnownRecord>, held: Map<String, HeldRecord>, outcome: MergeOutcome, startSeq: Long, left: MutableMap<String, String?>): Long {
    var seq = startSeq
    // A record held whole that this phone shows now (an update gave it a table) is written into that table too.
    val placed = held.filter { (k, h) -> h.waitingFor == null && k !in outcome.held && outcome.records[k]?.record?.gone == null }.keys
    // The other way round: one in a table that this phone holds whole from now on, such as a note the PC had deleted
    // that an older version still showed, comes out of it.
    val hidden = outcome.held.filter { (k, h) -> h.waitingFor == null && k !in held }.keys
    val changed = outcome.records.filter { (k, v) -> known[k] != v || k in placed || k in hidden }
    val find = { k: String -> outcome.records[k]?.record }
    // Deletes go first, children before parents, so a joined list's name is free before the one that stays is written.
    for ((k, v) in changed.filter { it.value.record.gone != null }.entries.sortedByDescending { schema.order(it.value.record.table) }) {
      val s = ++seq
      guarded(k, left) { codec.write(v.record, s, v.via, false) }
    }
    val live = changed.filter { it.value.record.gone == null }.entries.sortedBy { schema.order(it.value.record.table) }
    val seqs = live.associate { it.key to ++seq }
    // A row about to get another name gives up its old one first, so two that trade names land whichever is written first.
    val freed = live.filter { (k, v) -> k !in left && codec.keyChanged(known[k]?.record, v.record) }
    for ((k, v) in freed) guarded(k, left) { codec.freeKey(v.record) }
    // Twice, so a reference to a row written later in the same set (a step and its task) finds it. The second time
    // only the records with a reference that found nothing are written, which on a first sync of thousands is few of
    // them. When the first time took any row out of a table or freed a name, every record is written again as
    // before, since a row that pointed at one of those may need to find its new place.
    val removedBefore = codec.removed
    val again = LinkedHashSet<String>()
    for ((k, v) in live) guarded(k, left) { if (codec.write(v.record, seqs.getValue(k), v.via, merger.shows(v.record, find))) again += k }
    val everything = codec.removed != removedBefore || freed.isNotEmpty()
    var twice = 0
    for ((k, v) in live) {
      if (!everything && k !in again) continue
      twice++
      guarded(k, left) { codec.write(v.record, seqs.getValue(k), v.via, merger.shows(v.record, find)) }
    }
    writtenTwice = twice
    if (freed.any { it.key in left }) throw FreedNameLeft()
    for ((k, h) in held) if (h.waitingFor != null && k !in outcome.held && k !in outcome.records) codec.dropHeld(h.record.table, h.record.uid)
    for ((k, h) in outcome.held) if (k !in left) h.waitingFor?.let { codec.writeWaiting(h.record, it) }
    for ((k, why) in left) {
      val record = outcome.records.getValue(k).record
      if (why != null) codec.writeWaiting(record, why) else codec.dropHeld(record.table, record.uid)
    }
    return seq
  }

  private suspend fun guarded(k: String, left: MutableMap<String, String?>, block: suspend () -> Unit) {
    if (k in left) return
    try {
      db.savepoint(block)
    } catch (e: CancellationException) {
      throw e
    } catch (e: RuntimeException) {
      val why = refused(e)
      if (why == null && !unreadable(e)) throw e
      left[k] = why
      val named = forLog(k)
      log(
        if (why == null) "Sync skipped a record from another device ($named), since it has a value that can't be read."
        else "Sync couldn't write a record from another device here yet ($named, $why), so it waits and is tried again after each merge."
      )
    }
  }

  /** A value that can't be read: a wire value of the wrong type, a date that isn't one (kotlinx-datetime's parse errors are IllegalArgumentExceptions), a column of another type. */
  private fun unreadable(e: Throwable): Boolean = e is IllegalArgumentException || e is ClassCastException || e is ArithmeticException

  companion object {
    private val UUID = Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""")

    /** table/uid for a random uid, or only the table for one made from something else, such as a feed's own UID. */
    fun forLog(key: String): String {
      val table = key.substringBefore('/')
      val uid = key.substringAfter('/')
      return if (UUID.matches(uid)) "$table/$uid" else table
    }
  }
}
