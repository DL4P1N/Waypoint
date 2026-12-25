package io.github.dl4p1n.waypoint.sync.engine

import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.crypto.secureRandomBytes
import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.MergeOutcome
import io.github.dl4p1n.waypoint.data.sync.SyncAdopt
import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.B64
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The phone's synced data on the shared Room database (docs/design/sync-design.md 2.6), the same on Android and the iPhone:
 * the feed is sync_rows in seq order, staged pages wait in memory, and a merge runs [SyncMerger] on what the phone
 * knows and writes back only what changed, in one transaction with applying = 1, so the triggers log nothing of it.
 * Everything goes through Room's writer connection as plain androidx.sqlite statements ([SyncSql]), so it runs on any
 * SQLite driver. [afterMerge] runs once it's committed: the app sets its reminder alarms again and takes down
 * notifications for items that are done or gone. Rows schema.json keeps out of the database (the PC's bank profiles)
 * go to [privateRows], written once the transaction has committed. Only the preferences sync/schema.json lists
 * ([SyncSchema.syncs]) are sent or taken in. [schema] is that file, as each app packs it.
 */
class RoomSyncStore(
  private val db: RoomDatabase,
  private val schema: SyncSchema,
  private val identity: SyncIdentity,
  private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
  /** Hears of records skipped or held, by table and uid only. */
  private val log: (String) -> Unit = {},
  private val privateRows: PrivateRows = MemoryPrivateRows(),
  private val afterMerge: suspend (MergeSummary) -> Unit = {},
) : SyncStore {
  private fun phoneDb(sql: SyncSql) = PrivatePhoneDb(SqlitePhoneDb(sql), schema, privateRows)

  private val stagedLock = syncLock()
  private val staged = HashMap<String, MutableList<SyncRecord>>()

  private val device8: String get() = (identity.device ?: error("This phone isn't paired")).take(8)

  private val merger: SyncMerger get() = SyncMerger(schema, SyncApp.PHONE, identity::kindOf)

  override suspend fun device(): String = identity.device ?: error("This phone isn't paired")

  override suspend fun epoch(): String = io { clock(it)?.epoch ?: error("Sync is off") }

  /** Whether the change log is on: sync_clock has its row. */
  suspend fun isOn(): Boolean = io { clock(it) != null }

  /** The 8 hex device part of the clock row, or null while the change log is off. A restored database may have another's. */
  suspend fun clockDevice(): String? = io { clock(it)?.device }

  /**
   * The change number of the newest change made on this phone (sync_rows with no via), or 0 when there is none. What a
   * merge wrote came from a peer and has its via, so it doesn't move this: after a sync, a higher number than before it
   * means a change here that sync may not have sent yet.
   */
  suspend fun localChangeSeq(): Long =
    io { sql -> sql.prepared("SELECT COALESCE(MAX(seq), 0) FROM sync_rows WHERE via IS NULL") { c -> if (c.step()) c.getLong(0) else 0L } }

  /**
   * Turns the change log on, the first time this phone pairs: the clock row, a sync_rows entry for every row (all
   * born with one stamp), and the triggers. A database that already has a clock from another device id (restored
   * from a backup, or copied in) keeps its stamps, takes this device's id and a new epoch, and every peer reads its
   * feed again (2.9, steps 2 and 5).
   */
  suspend fun turnOn(now: Instant) {
    io { sql ->
      val existing = clock(sql)
      if (existing == null) {
        sql.exec("INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, 0, 0, 1, ?)", device8, now.toEpochMilliseconds(), newEpoch())
        SyncRestore.stampAll(sql, schema, nextStamp(sql, now.toEpochMilliseconds()))
        sql.exec("UPDATE sync_clock SET applying = 0")
      } else if (existing.device != device8) {
        sql.exec("UPDATE sync_clock SET device = ?, epoch = ?, applying = 0", device8, newEpoch())
        identity.resetCursors()
      }
      SyncTriggers.install(sql, schema)
    }
  }

  /**
   * The clock put right (docs/design/sync-design.md 2.8, [ClockFix]): a clock row more than a day past [now] goes back to
   * now, and this phone's changes stamped past now are stamped again, so the PC takes them. Returns whether it did.
   */
  suspend fun fixClockAhead(now: Instant): Boolean = io { sql -> ClockFix.restampAhead(sql, now.toEpochMilliseconds()) }

  override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int): SyncPage = io { sql ->
    val clock = clock(sql) ?: error("Sync is off")
    val reset = since.epoch != clock.epoch
    val from = if (reset) 0L else since.seq
    val codec = PhoneCodec(schema, zone(), phoneDb(sql), device8)
    val records = ArrayList<SyncRecord>()
    var bytes = 0
    var through = from
    var more = false
    for (row in sql.rows("SELECT table_name, uid, seq, via FROM sync_rows WHERE seq > ? ORDER BY seq", from)) {
      val seq = row["seq"] as Long
      // A page never ends inside one change number, so a cursor can't skip half of it.
      if ((records.size >= maxRecords || bytes >= maxBytes) && seq != through) {
        more = true
        break
      }
      through = seq
      if (row["via"] == peer || !schema.syncs(row["table_name"] as String, row["uid"] as String)) continue
      val record = codec.read(row["table_name"] as String, row["uid"] as String)?.takeIf { schema.syncs(it.table, it.uid) } ?: continue
      bytes += SyncJson.text(record).encodeToByteArray().size
      records += record
    }
    SyncPage(records, through, more, reset)
  }

  override suspend fun stage(peer: String, records: List<SyncRecord>) {
    val taken = records.filter { schema.syncs(it.table, it.uid) }
    stagedLock.locked { staged.getOrPut(peer) { ArrayList() } += taken }
  }

  override suspend fun dropStaged(peer: String) {
    stagedLock.locked { staged.remove(peer) }
  }

  override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult {
    val incoming = stagedLock.locked { staged.remove(peer).orEmpty() }
    var summary: MergeSummary? = null
    var privateDb: PrivatePhoneDb? = null
    val result = io { sql ->
      // A clock still days ahead would stamp what the merge decides days ahead too.
      ClockFix.restampAhead(sql, now.toEpochMilliseconds())
      val start = clock(sql) ?: error("Sync is off")
      val phoneDb = phoneDb(sql).also { privateDb = it }
      val codec = PhoneCodec(schema, zone(), phoneDb, device8)
      // Values held from before this version had a place for them are taken in first (doses, waits, feedback).
      sql.exec("UPDATE sync_clock SET applying = 1")
      codec.adoptHeldFields()
      sql.exec("UPDATE sync_clock SET applying = 0")
      val merger = merger
      val (known, held) = codec.readAll().let { (k, h) -> SyncAdopt.wholeRecords(schema, merger, k, h) }
      val outcome = merger.merge(peer, now.toEpochMilliseconds(), HlcClock(start.wall, start.counter), known, held, incoming)
      if (outcome.refused != null) return@io SyncMergeResult(0, emptyList(), outcome.refused)
      sql.exec("UPDATE sync_clock SET applying = 1")
      val closed = itemsClosed(phoneDb, outcome)
      // A record the database won't take waits in sync_held, and the rest of the merge still lands.
      val applied = SyncApply(schema, phoneDb, codec, merger, ::refusal, log).write(known, held, outcome, start.seq)
      sql.exec("UPDATE sync_clock SET applying = 0, wall = ?, counter = ?, seq = ?", outcome.clock.wall, outcome.clock.counter, applied.seq)
      val written = outcome.written.filter { it !in applied.left }
      summary = MergeSummary(written, closed)
      SyncMergeResult(incoming.size, written, null)
    }
    if (result.refused == null) {
      // The database's part has committed, so the rows kept apart from it follow.
      privateDb?.commit()
      identity.setCursor(peer, through, schema.settingKeys)
      summary?.let { afterMerge(it) }
    }
    return result
  }

  /**
   * After an update that syncs more settings this is back at the feed's start, once, so one the older version refused
   * isn't missed (docs/design/sync-design.md 1.8). What's already here merges as no change.
   */
  override suspend fun cursorFor(peer: String): SyncCursor? =
    identity.cursor(peer)?.let { if (identity.cursorSettings(peer) == schema.settingKeys) it else it.copy(seq = 0) }

  override suspend fun offerAgain(peer: String) = io { sql -> sql.exec("UPDATE sync_rows SET via = NULL WHERE via = ?", peer) }

  /**
   * A To do item's uid and its whole record as the phone keeps it now, for the reminder hand-off's ring, or null when
   * the item is gone, has no uid yet, or the change log is off.
   */
  suspend fun itemRecord(itemId: Long): Pair<String, SyncRecord>? = io { sql ->
    if (clock(sql) == null) return@io null
    val uid = sql.text("SELECT uid FROM items WHERE id = ?", itemId)
    if (uid.isNullOrEmpty()) return@io null
    PhoneCodec(schema, zone(), phoneDb(sql), device8).read("items", uid)?.takeIf { !it.isGone }?.let { uid to it }
  }

  /** Runs [block] on the open writer connection, as one immediate transaction: whole, or not at all. */
  suspend fun <T> transaction(block: suspend (SyncSql) -> T): T = io(block)

  /** The local ids of To do items the merge finished or took away, so their notifications can go. */
  private suspend fun itemsClosed(phoneDb: PhoneDb, outcome: MergeOutcome): List<Long> {
    val keys =
      outcome.written
        .filter { it.startsWith("items/") }
        .filter { k ->
          val r = outcome.records[k]?.record
          r == null || r.gone != null || (r.groups["close"]?.value?.get("done") as? JsonPrimitive)?.booleanOrNull == true
        }
    return keys.mapNotNull { k -> phoneDb.select("items", mapOf("uid" to k.substringAfter('/'))).firstOrNull()?.get("id") as Long? }
  }

  /** What a record the database wouldn't take waits for: write:<SQLite result code>, or null when the failure isn't the record's. */
  private fun refusal(e: Throwable): String? =
    when (sqliteCode(e)) {
      19 -> "write:19"
      20 -> "write:20"
      else -> null
    }

  private suspend fun <T> io(block: suspend (SyncSql) -> T): T = db.useWriterConnection { connection -> connection.immediateTransaction { block(PooledSql(this)) } }

  data class Clock(val device: String, val wall: Long, val counter: Int, val seq: Long, val epoch: String)

  companion object {
    suspend fun clock(sql: SyncSql): Clock? =
      sql.prepared("SELECT device, wall, counter, seq, epoch FROM sync_clock WHERE id = 1") { c ->
        if (c.step()) Clock(c.getText(0), c.getLong(1), c.getLong(2).toInt(), c.getLong(3), c.getText(4)) else null
      }

    /** Ticks the clock row for a change made now, and gives its stamp. */
    suspend fun nextStamp(sql: SyncSql, nowMs: Long): String {
      val clock = clock(sql)!!
      val (next, stamp) = HlcClock(clock.wall, clock.counter).tick(nowMs, clock.device)
      sql.exec("UPDATE sync_clock SET wall = ?, counter = ?", next.wall, next.counter)
      return stamp
    }

    /** 16 random bytes, base64url without padding. */
    fun newEpoch(): String = B64.encode(secureRandomBytes(16))
  }
}
