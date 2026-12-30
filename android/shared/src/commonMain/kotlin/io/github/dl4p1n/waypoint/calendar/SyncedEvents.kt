package io.github.dl4p1n.waypoint.calendar

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.calendar.links.NewEventIds
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.PooledSql
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.SyncSql
import io.github.dl4p1n.waypoint.sync.engine.exec
import io.github.dl4p1n.waypoint.sync.engine.rows
import io.github.dl4p1n.waypoint.sync.engine.text
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The PC's calendar events on the iPhone, for the calendars it has no link for itself. Sync brings them and keeps them
 * whole in sync_held, since Android reads its own links and has no place for the PC's (sync/schema.json,
 * calendar_events). [refresh] puts them in calendar_occurrences, the table every page, reminder and summary reads, as
 * the PC shows them: moved to the day the user gave, without the canceled ones, and typed by the synced corrections
 * ([SeriesCorrections]) at once. [sendDone] writes Done into the kept record as a change made here, so it goes to the PC
 * with the next sync.
 *
 * Android never makes one of these: there, a calendar read fills the table. A phone that never paired has nothing to
 * bring in, so its table is left as it is. So is every calendar this phone reads from a link of its own ([readHere],
 * their uids): its occurrences are that read's (links.CalendarLinkReader), and nothing here adds to them or takes them
 * away.
 */
class SyncedEvents(
  private val db: WaypointDatabase,
  private val corrections: SeriesCorrections,
  private val now: () -> Instant,
  private val zone: () -> TimeZone,
  private val readHere: () -> Set<String> = { emptySet() },
) {
  /** Says when [refresh] is worth running: at once, then after a sync, a restore or Done changed what's kept. */
  fun changes(): Flow<Set<String>> = db.invalidationTracker.createFlow("sync_held", "calendars", "calendar_type_rules")

  /**
   * Brings calendar_occurrences in line with the events kept from the PC, writing only what differs. An event keeps its
   * row, so its id, its match with a typed item and Not the same all stay, and so does one whose calendar gave it a new
   * UID ([NewEventIds]). Returns whether anything changed.
   */
  suspend fun refresh(): Boolean =
    db.useWriterConnection { connection ->
      connection.immediateTransaction {
        val sql = PooledSql(this)
        if (RoomSyncStore.clock(sql) == null) return@immediateTransaction false
        val dao = db.calendars()
        val own = readHere()
        val all = sql.rows("SELECT id, uid FROM calendars").associate { it["uid"] as String to it["id"] as Long }
        val calendars = all.filterKeys { it !in own }
        val ownIds = all.filterKeys { it in own }.values.toSet()
        val zone = zone()
        val arrived =
          kept(sql).sortedBy { SyncJson.newest(it) }.mapNotNull { record -> runCatching { row(record, calendars, zone) }.getOrNull() }
            // Two PCs can hold the same event under two uids: the one changed last is it.
            .associateBy { it.key }
        val had = sql.rows("SELECT DISTINCT calendar_id FROM calendar_occurrences").map { it["calendar_id"] as Long }.filter { it !in ownIds }.flatMap { dao.occurrencesOf(it) }.associateBy { it.key }
        val wanted =
          arrived.values.groupBy { it.calendarId }.flatMap { (calendarId, rows) ->
            val before = had.values.filter { it.calendarId == calendarId }
            val carried = NewEventIds.of(rows, before.map { it.eventUid to it.occurrence }.toSet(), before.filter { it.key !in arrived }).rows
            corrections.typed(calendarId, rows).map { row -> (had[row.key] ?: carried[row.eventUid to row.occurrence])?.let { row.inPlaceOf(it) } ?: row }
          }

        val kept = wanted.map { it.id }.toSet()
        val gone = had.filterKeys { it !in arrived }.values.map { it.id }.filter { it !in kept }
        val changed = wanted.filter { it.id != 0L && it != had[it.key] }
        val new = wanted.filter { it.id == 0L }
        gone.chunked(500).forEach { dao.deleteOccurrences(it) }
        if (changed.isNotEmpty()) dao.updateOccurrences(changed)
        if (new.isNotEmpty()) dao.insertOccurrences(new)
        gone.isNotEmpty() || changed.isNotEmpty() || new.isNotEmpty()
      }
    }

  /** Done, or open again, on the event's kept record, stamped as a change made on this phone. [at] is when, in local time. */
  suspend fun sendDone(occurrenceId: Long, done: Boolean, at: String?) {
    db.useWriterConnection { connection ->
      connection.immediateTransaction {
        val sql = PooledSql(this)
        if (RoomSyncStore.clock(sql) == null) return@immediateTransaction
        val event = db.calendars().occurrence(occurrenceId) ?: return@immediateTransaction
        val calendar = sql.text("SELECT uid FROM calendars WHERE id = ?", event.calendarId) ?: return@immediateTransaction
        for (record in kept(sql, event.eventUid)) {
          val values = SyncMerger.flat(record)
          if (SyncMerger.text(values["calendar"]) != calendar || SyncMerger.text(values["event_uid"]) != event.eventUid || SyncMerger.text(values["occurrence"]).orEmpty() != event.occurrence) continue
          if (flag(values["done"]) == done) continue
          write(sql, record, closed(record.groups["close"]?.value, done, at))
        }
      }
    }
  }

  private fun closed(was: JsonObject?, done: Boolean, at: String?): JsonObject {
    val values = LinkedHashMap(was.orEmpty())
    values["done"] = JsonPrimitive(done)
    values["done_at"] = at?.let(::JsonPrimitive) ?: JsonNull
    if ("canceled" !in values) values["canceled"] = JsonPrimitive(false)
    // As the PC's Done, which clears the mark History's Reopen leaves.
    if (done || "reopened" !in values) values["reopened"] = JsonPrimitive(false)
    return JsonObject(values)
  }

  /** Keeps [record] with a new close group, and logs it to be sent, as sync's triggers do for a row in a table. */
  private suspend fun write(sql: SyncSql, record: SyncRecord, close: JsonObject) {
    val device = RoomSyncStore.clock(sql)!!.device
    val stamp = RoomSyncStore.nextStamp(sql, now().toEpochMilliseconds())
    val before = record.groups["close"]
    val last = before?.stamp ?: record.born
    val base = if (last.substringAfterLast('-') == device) before?.base else last
    val changed = record.copy(groups = record.groups + ("close" to SyncGroup(stamp, base, close)))
    sql.exec("UPDATE sync_held SET record = ? WHERE table_name = ? AND uid = ?", SyncJson.text(changed), record.table, record.uid)
    sql.exec("UPDATE sync_clock SET seq = seq + 1")
    sql.exec("UPDATE sync_rows SET hlc = ?, seq = (SELECT seq FROM sync_clock), via = NULL WHERE table_name = ? AND uid = ?", stamp, record.table, record.uid)
  }

  /** The events kept whole, or only those whose record has [eventUid] in it somewhere. One that can't be read is left out. */
  private suspend fun kept(sql: SyncSql, eventUid: String? = null): List<SyncRecord> {
    val all = "SELECT record FROM sync_held WHERE table_name = '$TABLE' AND waiting_for IS NULL"
    val rows = if (eventUid == null) sql.rows(all) else sql.rows("$all AND instr(record, ?) > 0", JsonPrimitive(eventUid).toString())
    return rows.mapNotNull { row -> runCatching { SyncJson.parse(row["record"] as String) }.getOrNull() }
  }

  /** The record as the PC shows it, or null for a canceled event or one in a calendar this phone doesn't have. */
  private fun row(record: SyncRecord, calendars: Map<String, Long>, zone: TimeZone): OccurrenceEntity? {
    val values = SyncMerger.flat(record)
    fun text(name: String) = SyncMerger.text(values[name])
    val calendarId = calendars[text("calendar") ?: return null] ?: return null
    if (flag(values["canceled"])) return null
    // A day the user gave the event on the PC stands in for the feed's, with its own time or none, and no end.
    val moved = text("due_override")
    val start = text(if (moved == null) "due_at" else "due_override_at")?.let(Instant::parse)
    val end = if (moved == null && start != null) text("ends_at")?.let(Instant::parse) else null
    val day = start?.toLocalDateTime(zone)?.date ?: LocalDate.parse(moved ?: text("due_date")!!)
    val type = text("type") ?: EventType.Deadline.name
    return OccurrenceEntity(
      calendarId = calendarId,
      eventUid = text("event_uid")!!,
      occurrence = text("occurrence").orEmpty(),
      title = text("title")!!,
      group = text("course"),
      allDay = start == null,
      startAt = start?.toString(),
      endAt = end?.toString(),
      date = StoredForms.storeDate(day)!!,
      endDate = if (moved == null && start == null) text("end_date")?.let { LocalDate.parse(it).toString() } else null,
      location = text("location"),
      repeats = flag(values["repeats"]),
      type = type,
      guess = text("guess") ?: type,
      confidence = (values["confidence"] as? JsonPrimitive)?.intOrNull ?: 0,
      typeSource = text("type_source") ?: "guess",
      done = flag(values["done"]),
      doneAt = text("done_at"),
      hidden = flag(values["hidden"]),
    )
  }

  private val OccurrenceEntity.key get() = Triple(calendarId, eventUid, occurrence)

  /** One shown as a typed item follows that item's Done ([EventMatches]), so it keeps its own. */
  private fun OccurrenceEntity.inPlaceOf(old: OccurrenceEntity): OccurrenceEntity {
    val matched = old.matchSource == OccurrenceEntity.MATCH_AUTO
    return copy(
      id = old.id, matchedItemId = old.matchedItemId, matchSource = old.matchSource, itemStays = old.itemStays,
      done = if (matched) old.done else done, doneAt = if (matched) old.doneAt else doneAt,
    )
  }

  private fun flag(value: Any?): Boolean = (value as? JsonPrimitive)?.booleanOrNull == true

  companion object {
    private const val TABLE = "calendar_events"

    /** The synced tables an event on this phone is made from. */
    val TABLES = setOf(TABLE, "calendars", "calendar_type_rules")
  }
}
