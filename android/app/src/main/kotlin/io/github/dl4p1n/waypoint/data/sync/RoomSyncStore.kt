package io.github.dl4p1n.waypoint.data.sync

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatatypeMismatchException
import android.util.Base64
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** What a merge changed, for the app to act on: the local ids of To do items it finished or deleted. */
data class MergeSummary(val written: List<String>, val itemsClosed: List<Long>)

/**
 * The phone's synced data on Room (docs/sync-design.md 2.6): the feed is sync_rows in seq order, staged pages wait in
 * memory, and a merge runs [SyncMerger] on what the phone knows and writes back only what changed, in one
 * transaction with applying = 1, so the triggers log nothing of it. [afterMerge] runs once it's committed: the app
 * sets its reminder alarms again and takes down notifications for items that are done or gone. Rows schema.json keeps
 * out of the database (the PC's bank profiles) go to [privateRows], written once the transaction has committed.
 */
class RoomSyncStore(
  private val db: WaypointDatabase,
  private val schema: SyncSchema,
  private val identity: SyncIdentity,
  private val zone: () -> ZoneId = { ZoneId.systemDefault() },
  private val log: (String) -> Unit = { Log.w("WaypointSync", it) },
  private val privateRows: PrivateRows = MemoryPrivateRows(),
  private val afterMerge: suspend (MergeSummary) -> Unit = {},
) : SyncStore {
  private fun phoneDb(sql: SupportSQLiteDatabase) = PrivatePhoneDb(RoomPhoneDb(sql), schema, privateRows)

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
   * Turns the change log on, the first time this phone pairs: the clock row, a sync_rows entry for every row (all
   * born with one stamp), and the triggers. A database that already has a clock from another device id (restored
   * from Auto Backup, or copied in) keeps its stamps, takes this device's id and a new epoch, and every peer reads
   * its feed again (2.9, steps 2 and 5).
   */
  suspend fun turnOn(now: Instant) {
    io { sql ->
      val existing = clock(sql)
      if (existing == null) {
        sql.execSQL("INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, 0, 0, 1, ?)", arrayOf<Any?>(device8, now.toEpochMilli(), newEpoch()))
        SyncRestore.stampAll(sql, schema, nextStamp(sql, now.toEpochMilli()))
        sql.execSQL("UPDATE sync_clock SET applying = 0")
      } else if (existing.device != device8) {
        sql.execSQL("UPDATE sync_clock SET device = ?, epoch = ?, applying = 0", arrayOf<Any?>(device8, newEpoch()))
        identity.resetCursors()
      }
      SyncTriggers.install(sql, schema)
    }
  }

  override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int): SyncPage = io { sql ->
    val clock = clock(sql) ?: error("Sync is off")
    val reset = since.epoch != clock.epoch
    val from = if (reset) 0L else since.seq
    val codec = PhoneCodec(schema, zone(), phoneDb(sql), device8)
    val records = ArrayList<SyncRecord>()
    var bytes = 0
    var through = from
    var more = false
    sql.query("SELECT table_name, uid, seq, via FROM sync_rows WHERE seq > ? ORDER BY seq", arrayOf<Any?>(from)).use { c ->
      while (c.moveToNext()) {
        val seq = c.getLong(2)
        // A page never ends inside one change number, so a cursor can't skip half of it.
        if ((records.size >= maxRecords || bytes >= maxBytes) && seq != through) {
          more = true
          break
        }
        through = seq
        if (c.getString(3) == peer) continue
        val record = codec.read(c.getString(0), c.getString(1)) ?: continue
        bytes += SyncJson.text(record).toByteArray().size
        records += record
      }
    }
    SyncPage(records, through, more, reset)
  }

  override suspend fun stage(peer: String, records: List<SyncRecord>) {
    synchronized(staged) { staged.getOrPut(peer) { ArrayList() } += records }
  }

  override suspend fun dropStaged(peer: String) {
    synchronized(staged) { staged.remove(peer) }
  }

  override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult {
    val incoming = synchronized(staged) { staged.remove(peer).orEmpty() }
    var summary: MergeSummary? = null
    var privateDb: PrivatePhoneDb? = null
    val result = io { sql ->
      val start = clock(sql) ?: error("Sync is off")
      val phoneDb = phoneDb(sql).also { privateDb = it }
      val codec = PhoneCodec(schema, zone(), phoneDb, device8)
      // Values held from before this version had a place for them are taken in first (doses, waits, feedback).
      sql.execSQL("UPDATE sync_clock SET applying = 1")
      codec.adoptHeldFields()
      sql.execSQL("UPDATE sync_clock SET applying = 0")
      val merger = merger
      val (known, held) = codec.readAll().let { (k, h) -> SyncAdopt.wholeRecords(schema, merger, k, h) }
      val outcome = merger.merge(peer, now.toEpochMilli(), HlcClock(start.wall, start.counter), known, held, incoming)
      if (outcome.refused != null) return@io SyncMergeResult(0, emptyList(), outcome.refused)
      sql.execSQL("UPDATE sync_clock SET applying = 1")
      val closed = itemsClosed(phoneDb, outcome)
      // A record the database won't take waits in sync_held, and the rest of the merge still lands.
      val applied = SyncApply(schema, phoneDb, codec, merger, ::refusal, log).write(known, held, outcome, start.seq)
      sql.execSQL("UPDATE sync_clock SET applying = 0, wall = ?, counter = ?, seq = ?", arrayOf<Any?>(outcome.clock.wall, outcome.clock.counter, applied.seq))
      val written = outcome.written.filter { it !in applied.left }
      summary = MergeSummary(written, closed)
      SyncMergeResult(incoming.size, written, null)
    }
    if (result.refused == null) {
      // The database's part has committed, so the rows kept apart from it follow.
      withContext(Dispatchers.IO) { privateDb?.commit() }
      identity.setCursor(peer, through)
      summary?.let { afterMerge(it) }
    }
    return result
  }

  override suspend fun cursorFor(peer: String): SyncCursor? = identity.cursor(peer)

  /**
   * A To do item's uid and its whole record as the phone keeps it now, for the reminder hand-off's ring, or null when
   * the item is gone, has no uid yet, or the change log is off.
   */
  suspend fun itemRecord(itemId: Long): Pair<String, SyncRecord>? = io { sql ->
    if (clock(sql) == null) return@io null
    val uid = sql.query("SELECT uid FROM items WHERE id = ?", arrayOf<Any?>(itemId)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    if (uid.isNullOrEmpty()) return@io null
    PhoneCodec(schema, zone(), phoneDb(sql), device8).read("items", uid)?.takeIf { !it.isGone }?.let { uid to it }
  }

  /** The local ids of To do items the merge finished or took away, so their notifications can go. */
  private fun itemsClosed(phoneDb: PhoneDb, outcome: MergeOutcome): List<Long> =
    outcome.written
      .filter { it.startsWith("items/") }
      .filter { k ->
        val r = outcome.records[k]?.record
        r == null || r.gone != null || (r.groups["close"]?.value?.get("done") as? JsonPrimitive)?.booleanOrNull == true
      }
      .mapNotNull { k -> phoneDb.select("items", mapOf("uid" to k.substringAfter('/'))).firstOrNull()?.get("id") as Long? }

  /** What a record the database wouldn't take waits for: write:<SQLite error code>, or null when the failure isn't the record's. */
  private fun refusal(e: Throwable): String? =
    when (e) {
      is SQLiteConstraintException -> "write:19"
      is SQLiteDatatypeMismatchException -> "write:20"
      else -> null
    }

  private suspend fun <T> io(block: (SupportSQLiteDatabase) -> T): T =
    withContext(Dispatchers.IO) { db.runInTransaction(Callable { block(db.openHelper.writableDatabase) }) }

  data class Clock(val device: String, val wall: Long, val counter: Int, val seq: Long, val epoch: String)

  companion object {
    fun clock(sql: SupportSQLiteDatabase): Clock? =
      sql.query("SELECT device, wall, counter, seq, epoch FROM sync_clock WHERE id = 1").use { c ->
        if (c.moveToFirst()) Clock(c.getString(0), c.getLong(1), c.getInt(2), c.getLong(3), c.getString(4)) else null
      }

    /** Ticks the clock row for a change made now, and gives its stamp. */
    fun nextStamp(sql: SupportSQLiteDatabase, nowMs: Long): String {
      val clock = clock(sql)!!
      val (next, stamp) = HlcClock(clock.wall, clock.counter).tick(nowMs, clock.device)
      sql.execSQL("UPDATE sync_clock SET wall = ?, counter = ?", arrayOf<Any?>(next.wall, next.counter))
      return stamp
    }

    /** 16 random bytes, base64url without padding. */
    fun newEpoch(): String {
      val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
      return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    /** sync/schema.json, packed as an asset from the repo's own copy. */
    fun schema(context: Context): SyncSchema = SyncSchema.parse(context.assets.open("sync/schema.json").bufferedReader().use { it.readText() })
  }
}
