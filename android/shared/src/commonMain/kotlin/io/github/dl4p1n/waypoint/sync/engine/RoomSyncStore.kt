package io.github.dl4p1n.waypoint.sync.engine

import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.crypto.secureRandomBytes
import io.github.dl4p1n.waypoint.data.sync.HeldRecord
import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.KnownRecord
import io.github.dl4p1n.waypoint.data.sync.MergeOutcome
import io.github.dl4p1n.waypoint.data.sync.SyncAdopt
import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncPlace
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
 * ([SyncSchema.syncs]) are sent or taken in. [schema] is that file, as each app packs it. After a new pairing the
 * settings a person sets are held back, both ways, until it's known whose to keep ([SettingsChoice]).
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

  /**
   * What this phone's records were last looked over as, all of them ([lookOverMark]), or null before this run of
   * the app has asked. A merge reads only the records it needs ([MergeNeeds]), so it can't notice a held value or
   * record that has a place now, or a row this version keeps whole instead. Those change only when an update
   * brings other columns, tables or rules, or a restore brings a database from before one. So the first merge after
   * either reads everything, as every merge once did, and the mark is kept beside the database, where no restore
   * reaches it ([PrivateRows]).
   */
  private var lookedOver: String? = null
  private var lookedOverRead = false

  /**
   * For tests: when set, every merge is also decided the long way, from every record the phone holds, and this hears
   * how that differs from what was decided from the records [MergeNeeds] read (null when it doesn't).
   */
  var comparedWithAll: ((String?) -> Unit)? = null

  /** How many of the phone's records the last merge read, and whether it read them all. For tests and measuring. */
  var lastRead: Pair<Int, Boolean> = 0 to false
    private set

  /** Where the last merge's time went, in milliseconds: reading, deciding, writing. For tests and measuring. */
  var lastTimings: String = ""
    private set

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
   *
   * A database with no change log has merged nothing, whatever the identity remembers of earlier syncs. A paired
   * phone gets one when its data was damaged and it began again empty, as Android does. So the cursors start over
   * too, and the next sync reads every peer's feed from the start and brings back what they have. Its own feed has
   * no deletes in it, so nothing goes from the other devices.
   */
  suspend fun turnOn(now: Instant) {
    io { sql ->
      val existing = clock(sql)
      if (existing == null) {
        sql.exec("INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, 0, 0, 1, ?)", device8, now.toEpochMilliseconds(), newEpoch())
        SyncRestore.stampAll(sql, schema, nextStamp(sql, now.toEpochMilliseconds()))
        sql.exec("UPDATE sync_clock SET applying = 0")
        identity.resetCursors()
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

  override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int, after: SyncPlace?): SyncPage = io { sql ->
    val clock = clock(sql) ?: error("Sync is off")
    val reset = since.epoch != clock.epoch
    val from = if (reset) 0L else since.seq
    val codec = PhoneCodec(schema, zone(), phoneDb(sql), device8)
    // While a new pairing's settings question is open, this phone's settings stay here.
    val choice = identity.settingsChoice
    val records = ArrayList<SyncRecord>()
    var bytes = 0
    // The last change number read to its end, the one being read, and the last of its records read.
    var through = from
    var current = from
    var place: SyncPlace? = null
    var more = false
    var tooBig = 0
    // One change number can hold more records than a page takes: a deleted item goes with all its History. The cursor
    // only counts whole change numbers, so a page that ends inside one says where ([SyncPage.after]), and the next
    // goes on from there. Records of one number are read in the order of table, then uid, sorted here so that the
    // order and [after] are compared the same way.
    val rows =
      sql.rows("SELECT table_name, uid, seq, via FROM sync_rows WHERE seq > ? ORDER BY seq", from)
        .sortedWith(compareBy({ it["seq"] as Long }, { SyncPlace(it["table_name"] as String, it["uid"] as String) }))
    val first = rows.firstOrNull()?.get("seq") as Long?
    for (row in rows) {
      val seq = row["seq"] as Long
      val at = SyncPlace(row["table_name"] as String, row["uid"] as String)
      if (after != null && seq == first && at <= after) {
        current = seq
        place = at
        continue
      }
      if (seq != current) {
        through = current
        current = seq
        place = null
      }
      if (records.size >= maxRecords || bytes >= maxBytes) {
        more = true
        break
      }
      place = at
      if (row["via"] == peer || !schema.syncs(at.table, at.uid) || SettingsChoice.holds(schema, choice, at.table, at.uid)) continue
      val record = codec.read(at.table, at.uid)?.takeIf { schema.syncs(it.table, it.uid) } ?: continue
      val size = SyncJson.text(record).encodeToByteArray().size
      // One record that's more than a message can carry, such as a note of many megabytes, can never be sent. It's
      // passed over, so it doesn't hold back every change after it for good, and goes once it's smaller: changing it
      // gives it a new change number.
      if (size > MAX_RECORD_BYTES) {
        tooBig++
        continue
      }
      bytes += size
      records += record
    }
    if (tooBig > 0) log("Sync left out $tooBig record(s) too big to send. They go once they're smaller.")
    if (more) SyncPage(records, through, more = true, reset, after = place) else SyncPage(records, current, more = false, reset)
  }

  override suspend fun stage(peer: String, records: List<SyncRecord>) {
    // A table only a newer PC has: this version has nowhere to keep it, and the PC keeps it until the app is updated.
    val taken = records.filter { schema.table(it.table) != null && schema.syncs(it.table, it.uid) }
    stagedLock.locked { staged.getOrPut(peer) { ArrayList() } += taken }
  }

  override suspend fun dropStaged(peer: String) {
    stagedLock.locked {
      staged.remove(peer)
      kept.remove(peer)
    }
  }

  /** Where the pages kept from a session that broke off started and how far they go, by peer. In memory, like the pages. */
  private val kept = HashMap<String, Pair<SyncCursor?, SyncCursor>>()

  override suspend fun keepStaged(peer: String, from: SyncCursor?, through: SyncCursor) {
    stagedLock.locked { if (staged[peer].isNullOrEmpty()) kept.remove(peer) else kept[peer] = from to through }
  }

  override suspend fun stagedThrough(peer: String, from: SyncCursor?, epoch: String): SyncCursor? {
    val through = stagedLock.locked { kept[peer]?.takeIf { it.first == from && it.second.epoch == epoch && !staged[peer].isNullOrEmpty() }?.second }
    if (through == null) dropStaged(peer)
    return through
  }

  override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult {
    // A record that came twice (it changed on the PC between a session that broke off and the one that went on from
    // it) counts once, as its latest copy.
    val arrived = stagedLock.locked {
      kept.remove(peer)
      val all = staged.remove(peer).orEmpty()
      val latest = LinkedHashMap<String, SyncRecord>()
      for (record in all) latest[SyncMerger.key(record)] = record
      if (latest.size == all.size) all else latest.values.toList()
    }
    var summary: MergeSummary? = null
    var privateDb: PrivatePhoneDb? = null
    var looked: String? = null
    // A new pairing's settings question, as it stood when this merge began, and as it stands once it has committed.
    val choice = identity.settingsChoice
    var choiceAfter = choice
    val result = io { sql ->
      // A clock still days ahead would stamp what the merge decides days ahead too.
      ClockFix.restampAhead(sql, now.toEpochMilliseconds())
      // The settings a pairing asks about stay out of the merge until it's known whose to keep, and are stamped to
      // win or lose once it is.
      val settings = choice?.let { SettingsChoice.step(sql, schema, it, arrived, now.toEpochMilliseconds()) }
      val incoming = settings?.incoming ?: arrived
      choiceAfter = settings?.next
      val start = clock(sql) ?: error("Sync is off")
      val phoneDb = phoneDb(sql).also { privateDb = it }
      val codec = PhoneCodec(schema, zone(), phoneDb, device8)
      val merger = merger
      val compare = comparedWithAll
      if (!lookedOverRead) {
        lookedOver = privateRows.read()[LOOKED_OVER]?.get(LOOKED_OVER_AS) as? String
        lookedOverRead = true
      }
      val mark = lookOverMark(sql, start.epoch)
      val first = lookedOver != mark
      // Values held from before this version had a place for them are taken in first (doses, waits, feedback).
      if (first) {
        sql.exec("UPDATE sync_clock SET applying = 1")
        codec.adoptHeldFields()
        sql.exec("UPDATE sync_clock SET applying = 0")
      }
      val nowMs = now.toEpochMilliseconds()
      val clock = HlcClock(start.wall, start.counter)
      val decide = { known: Map<String, KnownRecord>, held: Map<String, HeldRecord> -> merger.merge(peer, nowMs, clock, known, held, incoming) }
      val adopt = { known: Map<String, KnownRecord>, held: Map<String, HeldRecord> -> SyncAdopt.wholeRecords(schema, merger, known, held) }
      val waiting = (sql.rows("SELECT COUNT(*) AS n FROM sync_held WHERE waiting_for IS NOT NULL").first()["n"] as Long).toInt()
      val records = (sql.rows("SELECT COUNT(*) AS n FROM sync_rows").first()["n"] as Long).toInt()
      // When most of what the phone holds came in again (a first sync, or the PC put a backup in place), reading
      // record by record what the rules ask for costs more than reading everything once.
      val all = compare == null && (first || (incoming.size + waiting) * ALL_WHEN_ONE_IN > records)
      val watch = kotlin.time.TimeSource.Monotonic.markNow()
      val decided =
        if (all) codec.readAll().let { (k, h) -> adopt(k, h) }.let { (k, h) -> Decided(k, h, decide(k, h)) }
        // A comparison covers a first merge too: what's held and could be shown now is read as well, as all would find it.
        else MergeNeeds(schema, merger, codec, phoneDb, sql).let { needs -> needs.decide(incoming, if (first) heldWithATable(sql, merger) else emptyList(), adopt, decide) }
      lastRead = decided.known.size to all
      if (compare != null) {
        val (allKnown, allHeld) = codec.readAll().let { (k, h) -> adopt(k, h) }
        compare(MergeNeeds.difference(decided, allKnown, allHeld, decide(allKnown, allHeld)))
      }
      val known = decided.known
      val held = decided.held
      val outcome = decided.outcome
      if (outcome.refused != null) return@io SyncMergeResult(0, emptyList(), outcome.refused)
      val decidedMs = watch.elapsedNow().inWholeMilliseconds
      if (all || compare != null) looked = mark
      sql.exec("UPDATE sync_clock SET applying = 1")
      val closed = itemsClosed(phoneDb, outcome)
      // A record the database won't take waits in sync_held, and the rest of the merge still lands.
      val apply = SyncApply(schema, phoneDb, codec, merger, ::refusal, log)
      val applied = apply.write(known, held, outcome, start.seq)
      sql.exec("UPDATE sync_clock SET applying = 0, wall = ?, counter = ?, seq = ?", outcome.clock.wall, outcome.clock.counter, applied.seq)
      lastTimings = "${incoming.size} in, read and decided in $decidedMs ms, written in ${watch.elapsedNow().inWholeMilliseconds - decidedMs} ms (${apply.writtenTwice} twice)"
      val written = outcome.written.filter { it !in applied.left }
      summary = MergeSummary(written, closed)
      SyncMergeResult(incoming.size, written, null)
    }
    if (result.refused == null) {
      looked?.takeIf { it != lookedOver }?.let {
        lookedOver = it
        privateRows.write(mapOf(LOOKED_OVER to mapOf(LOOKED_OVER_AS to it)))
      }
      // The database's part has committed, so the rows kept apart from it follow.
      privateDb?.commit()
      identity.setCursor(peer, through, schema.takesIn)
      // After the cursor: if the app is closed in between, the feed is read from the start and settled again, which
      // comes out the same.
      if (choiceAfter != choice) identity.setSettingsChoice(choiceAfter)
      summary?.let { afterMerge(it) }
    }
    return result
  }

  /**
   * After an update that syncs more settings or tables this is back at the feed's start, once, so one the older version refused
   * isn't missed (docs/design/sync-design.md 1.8). What's already here merges as no change. The same while a merge
   * is still to find out whether to ask "Which settings do you want to keep?", or to settle its answer: the PC's
   * settings were left out of every merge while it was open, and that merge needs them all ([SettingsChoice]).
   */
  override suspend fun cursorFor(peer: String): SyncCursor? =
    identity.cursor(peer)?.let { if (identity.cursorSettings(peer) == schema.takesIn && !SettingsChoice.needsWholeFeed(identity.settingsChoice)) it else it.copy(seq = 0) }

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

  /**
   * What tells one look over everything from the next: the feed's epoch (a restore starts another), the database's
   * version (an update that adds a column or table moves it), sync/schema.json as this version packs it, and
   * [LOOK_OVER_RULES] for what only the code decides.
   */
  private suspend fun lookOverMark(sql: SyncSql, epoch: String): String =
    "$epoch|${sql.rows("PRAGMA user_version").firstOrNull()?.values?.firstOrNull()}|${schema.fingerprint}|$LOOK_OVER_RULES"

  /**
   * The records sync_held keeps whole that could be shown now, going by their own values, for [SyncAdopt] to let out
   * any an update gave a table. A record held for its parent's sake is among them; the events of the PC's calendars,
   * which the phone has no table for, never are.
   */
  private suspend fun heldWithATable(sql: SyncSql, merger: SyncMerger): List<String> {
    val tables = schema.tables.filter { it.android != null }.map { it.name }
    if (tables.isEmpty()) return emptyList()
    val found = ArrayList<String>()
    for (row in sql.rows("SELECT record FROM sync_held WHERE waiting_for IS NULL AND table_name IN (${tables.joinToString(", ") { "?" }})", *tables.toTypedArray())) {
      val record = SyncJson.parse(row["record"] as String)
      if (record.gone == null && merger.shows(record) { null }) found += SyncMerger.key(record)
    }
    return found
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
    /** The most one record's JSON can be and still fit a message ([Framing.MAX_BYTES]), with room for the rest of the message. */
    const val MAX_RECORD_BYTES = Framing.MAX_BYTES - 4096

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

    /** A merge reads every record when more than one in this many came in. */
    private const val ALL_WHEN_ONE_IN = 4

    /** Where [PrivateRows] keeps what the records were last looked over as. No table has this name, so it's no row's. */
    private const val LOOKED_OVER = "sync/looked_over"
    private const val LOOKED_OVER_AS = "as"

    /**
     * Goes up when code changes which records the phone shows without sync/schema.json or the database changing
     * ([SyncMerger.shows]), so the next merge after that update looks over everything once.
     */
    private const val LOOK_OVER_RULES = 1

    /** 16 random bytes, base64url without padding. */
    fun newEpoch(): String = B64.encode(secureRandomBytes(16))
  }
}
