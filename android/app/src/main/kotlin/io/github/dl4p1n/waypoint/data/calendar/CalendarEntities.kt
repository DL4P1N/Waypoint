package io.github.dl4p1n.waypoint.data.calendar

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.CalendarGroup
import io.github.dl4p1n.waypoint.core.StandInRow
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.FetchState
import io.github.dl4p1n.waypoint.core.calendar.OccurrenceTyping
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import io.github.dl4p1n.waypoint.core.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.data.Synced
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * A calendar link the user added, with the PC's planned `calendars` columns (docs/general-calendar-plan.md 4.2). The
 * link itself is not here: it's a secret, kept in its own preferences file that backups leave out (CalendarLinkStore).
 * Deleting sets removed_at, so Undo brings the calendar and its events back. It syncs, without its link.
 */
@Entity(tableName = "calendars", indices = [Index(value = ["uid"], unique = true)])
data class CalendarEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  @ColumnInfo(defaultValue = "''") val host: String = "",
  /** An EventType name, or null. */
  val usually: String? = null,
  @ColumnInfo(name = "travel_minutes", defaultValue = "0") val travelMinutes: Int = 0,
  @ColumnInfo(defaultValue = "1") val reminders: Boolean = true,
  @ColumnInfo(name = "leave_alerts", defaultValue = "0") val leaveAlerts: Boolean = false,
  @ColumnInfo(defaultValue = "0") val position: Int = 0,
  /** Local wall time, as the PC writes moments. */
  @ColumnInfo(name = "added_at") val addedAt: String,
  @ColumnInfo(name = "removed_at") val removedAt: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toInfo() =
    CalendarInfo(id, uid, name, host, usually?.let { runCatching { EventType.valueOf(it) }.getOrNull() }, travelMinutes, reminders, leaveAlerts, position)
}

/**
 * How reading each calendar went, as the PC's CalendarFetchState: ETag, Last-Modified, the body's hash, and the
 * back-off after failures. It changes every hour, so it's kept apart from [CalendarEntity] and never syncs: each device
 * reads its own links. [found] is how many occurrences the last read kept.
 */
@Entity(tableName = "calendar_reads")
data class CalendarReadEntity(
  @PrimaryKey @ColumnInfo(name = "calendar_id") val calendarId: Long,
  val etag: String? = null,
  @ColumnInfo(name = "last_modified") val lastModified: String? = null,
  @ColumnInfo(name = "body_hash") val bodyHash: String? = null,
  @ColumnInfo(name = "checked_at") val checkedAt: String? = null,
  @ColumnInfo(name = "content_changed_at") val contentChangedAt: String? = null,
  @ColumnInfo(name = "last_error") val lastError: String? = null,
  @ColumnInfo(defaultValue = "0") val failures: Int = 0,
  @ColumnInfo(name = "next_try_at") val nextTryAt: String? = null,
  @ColumnInfo(defaultValue = "0") val found: Int = 0,
  /** Set when a repeat rule Waypoint can't read cut a series short. */
  @ColumnInfo(defaultValue = "0") val partial: Boolean = false,
  /** When the last try was, good or not. */
  @ColumnInfo(name = "tried_at") val triedAt: String? = null,
) {
  fun toState() =
    FetchState(etag, lastModified, bodyHash, checkedAt?.let(Instant::parse), contentChangedAt?.let(Instant::parse), lastError, failures, nextTryAt?.let(Instant::parse))

  companion object {
    fun of(calendarId: Long, state: FetchState, found: Int, partial: Boolean, triedAt: Instant) =
      CalendarReadEntity(
        calendarId,
        state.etag,
        state.lastModified,
        state.bodyHash,
        state.checkedAt?.toString(),
        state.changedAt?.toString(),
        state.lastError,
        state.failures,
        state.nextTryAt?.toString(),
        found,
        partial,
        triedAt.toString(),
      )
  }
}

/**
 * One occurrence read from a calendar, with its type, keyed by calendar, event UID and occurrence as on the PC. A read
 * replaces them, keeping done marks on the occurrences that are still there. They're rebuilt from the link on every
 * read, so they never sync: the PC reads its own links.
 */
@Entity(
  tableName = "calendar_occurrences",
  indices = [Index(value = ["calendar_id", "event_uid", "occurrence"], unique = true), Index(value = ["date"])],
)
data class OccurrenceEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "calendar_id") val calendarId: Long,
  @ColumnInfo(name = "event_uid") val eventUid: String,
  val occurrence: String,
  val title: String,
  @ColumnInfo(name = "grp") val group: String? = null,
  @ColumnInfo(name = "all_day") val allDay: Boolean,
  /** UTC instants, or null for all-day. */
  @ColumnInfo(name = "start_at") val startAt: String? = null,
  @ColumnInfo(name = "end_at") val endAt: String? = null,
  val date: String,
  @ColumnInfo(name = "end_date") val endDate: String? = null,
  val location: String? = null,
  @ColumnInfo(defaultValue = "0") val repeats: Boolean = false,
  /** The type in use, the guesser's top type, its confidence and where the type came from (guess, user, title). */
  val type: String,
  val guess: String,
  @ColumnInfo(defaultValue = "0") val confidence: Int = 0,
  @ColumnInfo(name = "type_source") val typeSource: String,
  @ColumnInfo(defaultValue = "0") val done: Boolean = false,
  @ColumnInfo(name = "done_at") val doneAt: String? = null,
  /** A correction hides its series. */
  @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
  /** The typed item this event is the same as (plan 2.5), and how: "auto" when matched, "refused" after Not the same. */
  @ColumnInfo(name = "matched_item_id") val matchedItemId: Long? = null,
  @ColumnInfo(name = "match_source") val matchSource: String? = null,
  /** Set by Undo after the typed item followed this event to a new date: the item keeps its own date from then on. */
  @ColumnInfo(name = "item_stays", defaultValue = "0") val itemStays: Boolean = false,
) {
  fun toStored() =
    StoredOccurrence(
      id = id,
      calendarId = calendarId,
      eventUid = eventUid,
      occurrence = occurrence,
      title = title,
      group = group,
      allDay = allDay,
      start = startAt?.let(Instant::parse),
      end = endAt?.let(Instant::parse),
      date = LocalDate.parse(date),
      endDate = endDate?.let(LocalDate::parse),
      location = location,
      repeats = repeats,
      type = runCatching { EventType.valueOf(type) }.getOrDefault(EventType.Event),
      done = done,
      guess = runCatching { EventType.valueOf(guess) }.getOrDefault(EventType.Event),
      confidence = confidence,
      typeSource = TypeSource.entries.firstOrNull { it.name.equals(typeSource, ignoreCase = true) } ?: TypeSource.Guess,
      hidden = hidden,
      matchedItemId = matchedItemId?.takeIf { matchSource == MATCH_AUTO },
    )

  fun toTyping() =
    OccurrenceTyping(
      eventUid,
      title,
      runCatching { EventType.valueOf(type) }.getOrDefault(EventType.Event),
      runCatching { EventType.valueOf(guess) }.getOrDefault(EventType.Event),
      confidence,
      TypeSource.entries.firstOrNull { it.name.equals(typeSource, ignoreCase = true) } ?: TypeSource.Guess,
      hidden,
    )

  fun withTyping(t: OccurrenceTyping) =
    copy(type = t.type.name, guess = t.guess.name, confidence = t.confidence, typeSource = t.source.name.lowercase(), hidden = t.hidden)

  companion object {
    const val MATCH_AUTO = "auto"
    const val MATCH_REFUSED = "refused"
  }
}

/**
 * The regular schedule: anything that happens every week, typed by hand, with the PC's planned `regular_schedule`
 * columns (plan 4.2). Days are "Monday,Wednesday", times "HH:mm", skip dates "2026-10-16,2026-11-26". Deleting sets
 * removed_at, so Undo brings it back. It syncs.
 */
@Entity(tableName = "regular_schedule", indices = [Index(value = ["uid"], unique = true)])
data class RegularEntryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  val type: String,
  val place: String? = null,
  val days: String,
  @ColumnInfo(name = "start_time") val startTime: String,
  @ColumnInfo(name = "end_time") val endTime: String,
  @ColumnInfo(name = "travel_minutes", defaultValue = "0") val travelMinutes: Int = 0,
  @ColumnInfo(name = "leave_alerts", defaultValue = "1") val leaveAlerts: Boolean = true,
  @ColumnInfo(name = "plan_night", defaultValue = "1") val planNight: Boolean = true,
  @ColumnInfo(name = "starts_on") val startsOn: String? = null,
  @ColumnInfo(name = "ends_on") val endsOn: String? = null,
  @ColumnInfo(name = "skip_dates") val skipDates: String? = null,
  @ColumnInfo(defaultValue = "0") val position: Int = 0,
  @ColumnInfo(name = "added_at") val addedAt: String,
  @ColumnInfo(name = "removed_at") val removedAt: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  /** The entry, or null when a value from another device can't be read. */
  fun toEntry(): ScheduleEntry? =
    runCatching {
        ScheduleEntry(
          id = id.toString(),
          name = name,
          type = EventType.valueOf(type),
          days = days.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { DayOfWeek.valueOf(it.uppercase()) }.toSet(),
          start = Formats.readTime(startTime)!!,
          end = Formats.readTime(endTime)!!,
          place = place,
          travelMinutes = travelMinutes,
          leaveAlerts = leaveAlerts && EventType.valueOf(type) != EventType.Shift,
          planNight = planNight,
          startsOn = startsOn?.let(LocalDate::parse),
          endsOn = endsOn?.let(LocalDate::parse),
          skipDates = skipDates.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(LocalDate::parse).toSet(),
        )
      }
      .getOrNull()

  companion object {
    /** "Monday,Wednesday", in the PC's DayOfWeek names. */
    fun days(days: Set<DayOfWeek>): String = days.sorted().joinToString(",") { it.name.lowercase().replaceFirstChar(Char::uppercase) }

    fun skip(dates: Set<LocalDate>): String? = dates.sorted().joinToString(",").ifEmpty { null }
  }
}

/**
 * SQL that is true when occurrence `o` (of calendar `c`) isn't the same event as one in a calendar higher in the list
 * (docs/general-calendar-plan.md 2.4, the PC's EventShows): the same UID and occurrence, or the same title, ignoring
 * case, on the same date at the same start (both untimed for all-day). The one higher up (lower position, then lower
 * id), in a calendar in use and not hidden, is the one that shows.
 */
const val NOT_SHOWN_HIGHER =
  "NOT EXISTS (SELECT 1 FROM calendar_occurrences d JOIN calendars dc ON dc.id = d.calendar_id AND dc.removed_at IS NULL " +
    "WHERE d.calendar_id <> o.calendar_id AND d.hidden = 0 " +
    "AND ((d.event_uid = o.event_uid AND d.occurrence = o.occurrence) OR (lower(d.title) = lower(o.title) AND d.date = o.date AND d.start_at IS o.start_at)) " +
    "AND (dc.position < c.position OR (dc.position = c.position AND dc.id < c.id)))"

@Dao
interface CalendarDao {
  @Query("SELECT * FROM calendars WHERE removed_at IS NULL ORDER BY position, id") fun observeActive(): Flow<List<CalendarEntity>>

  @Query("SELECT * FROM calendars WHERE removed_at IS NULL ORDER BY position, id") suspend fun active(): List<CalendarEntity>

  @Query("SELECT * FROM calendars WHERE id = :id") suspend fun find(id: Long): CalendarEntity?

  @Insert suspend fun insert(calendar: CalendarEntity): Long

  @Update suspend fun update(calendar: CalendarEntity)

  @Query("UPDATE calendars SET removed_at = :at WHERE id = :id AND removed_at IS NULL") suspend fun remove(id: Long, at: String): Int

  @Query("UPDATE calendars SET removed_at = NULL WHERE id = :id") suspend fun restore(id: Long)

  @Query("SELECT * FROM calendar_reads") fun observeReads(): Flow<List<CalendarReadEntity>>

  @Query("SELECT * FROM calendar_reads WHERE calendar_id = :id") suspend fun read(id: Long): CalendarReadEntity?

  @Upsert suspend fun saveRead(read: CalendarReadEntity)

  @Query(
    "SELECT o.* FROM calendar_occurrences o JOIN calendars c ON c.id = o.calendar_id " +
      "WHERE c.removed_at IS NULL AND o.hidden = 0 AND o.date <= :last AND COALESCE(o.end_date, o.date) >= :first AND " + NOT_SHOWN_HIGHER + " " +
      "ORDER BY o.date, o.start_at"
  )
  fun observeBetween(first: String, last: String): Flow<List<OccurrenceEntity>>

  @Query(
    "SELECT o.* FROM calendar_occurrences o JOIN calendars c ON c.id = o.calendar_id " +
      "WHERE c.removed_at IS NULL AND o.hidden = 0 AND o.date <= :last AND COALESCE(o.end_date, o.date) >= :first AND " + NOT_SHOWN_HIGHER + " " +
      "ORDER BY o.date, o.start_at"
  )
  suspend fun occurrencesBetween(first: String, last: String): List<OccurrenceEntity>

  /**
   * The course groups in each calendar's shown events from [today] on, for To do's and Week's filters: not hidden and
   * not shown from a calendar higher in the list (plan 2.4).
   */
  @Query(
    "SELECT DISTINCT o.calendar_id AS calendarId, o.grp AS `group` FROM calendar_occurrences o JOIN calendars c ON c.id = o.calendar_id " +
      "WHERE c.removed_at IS NULL AND o.hidden = 0 AND o.grp IS NOT NULL AND o.grp <> '' AND COALESCE(o.end_date, o.date) >= :today AND " + NOT_SHOWN_HIGHER
  )
  fun observeGroups(today: String): Flow<List<CalendarGroup>>

  @Query("SELECT * FROM calendar_occurrences WHERE calendar_id = :calendarId") suspend fun occurrencesOf(calendarId: Long): List<OccurrenceEntity>

  @Insert suspend fun insertOccurrences(rows: List<OccurrenceEntity>)

  @Update suspend fun updateOccurrences(rows: List<OccurrenceEntity>)

  @Query("DELETE FROM calendar_occurrences WHERE id IN (:ids)") suspend fun deleteOccurrences(ids: List<Long>)

  @Query("UPDATE calendar_occurrences SET done = :done, done_at = :at WHERE id = :id") suspend fun setDone(id: Long, done: Boolean, at: String?)

  @Query("SELECT * FROM calendar_occurrences WHERE id = :id") suspend fun occurrence(id: Long): OccurrenceEntity?

  /** Rows Check these may list: guessed, not hidden, today or later, in calendars still in use. */
  @Query(
    "SELECT o.* FROM calendar_occurrences o JOIN calendars c ON c.id = o.calendar_id " +
      "WHERE c.removed_at IS NULL AND o.hidden = 0 AND o.type_source = 'guess' AND o.confidence < :threshold AND COALESCE(o.end_date, o.date) >= :today " +
      "AND " + NOT_SHOWN_HIGHER + " " +
      "ORDER BY c.position, c.id, o.date, o.start_at"
  )
  fun observeUnsure(threshold: Int, today: String): Flow<List<OccurrenceEntity>>

  /** Unmatched occurrences that may be matched to a typed item: not done, from [from] on, and not shown from a higher calendar. */
  @Query(
    "SELECT o.* FROM calendar_occurrences o JOIN calendars c ON c.id = o.calendar_id " +
      "WHERE o.matched_item_id IS NULL AND o.match_source IS NULL AND o.done = 0 AND o.date >= :from AND " + NOT_SHOWN_HIGHER + " ORDER BY o.id"
  )
  suspend fun matchable(from: String): List<OccurrenceEntity>

  @Query("SELECT * FROM calendar_occurrences WHERE match_source = 'auto'") suspend fun matched(): List<OccurrenceEntity>

  @Query("UPDATE calendar_occurrences SET matched_item_id = :itemId, match_source = 'auto' WHERE id = :id") suspend fun setMatch(id: Long, itemId: Long)

  @Query("UPDATE calendar_occurrences SET matched_item_id = NULL, match_source = NULL WHERE id = :id") suspend fun clearMatch(id: Long)

  /** Not the same: the event and the typed item stay apart, for good. Returns how many were split. */
  @Query("UPDATE calendar_occurrences SET match_source = 'refused' WHERE matched_item_id = :itemId AND match_source = 'auto'") suspend fun refuseMatch(itemId: Long): Int

  /** Open typed items that may be the same as a calendar event (plan 2.5). One split with Not the same never is again. */
  @Query(
    "SELECT id, kind, title, due_date AS dueDate, due_time AS dueTime FROM items " +
      "WHERE done = 0 AND canceled = 0 AND due_date IS NOT NULL AND due_date >= :from AND kind IN ('Task', 'Deadline', 'Exam', 'Event', 'Reminder') " +
      "AND id NOT IN (SELECT matched_item_id FROM calendar_occurrences WHERE matched_item_id IS NOT NULL) ORDER BY id"
  )
  suspend fun openItems(from: String): List<OpenItemRow>

  @Query("SELECT id, done, canceled FROM items WHERE id IN (:ids)") suspend fun itemStates(ids: List<Long>): List<ItemStateRow>

  /** Undo after a follow: the typed item keeps its date, and no read moves it with these events again. */
  @Query("UPDATE calendar_occurrences SET item_stays = 1 WHERE matched_item_id = :itemId AND match_source = 'auto'") suspend fun keepItemDate(itemId: Long)

  /** The typed items that may follow their event to a new date, as following reads them. */
  @Query("SELECT id, title, due_date AS dueDate, done, canceled, recurrence FROM items WHERE id IN (:ids)") suspend fun followItems(ids: List<Long>): List<FollowItemRow>

  /** Each auto match in a calendar in use, with the calendar's place in the list, for the filters (plan 2.4 and 2.5). */
  @Query(
    "SELECT o.matched_item_id AS itemId, o.calendar_id AS calendarId, o.grp AS `group`, c.position AS position FROM calendar_occurrences o " +
      "JOIN calendars c ON c.id = o.calendar_id WHERE c.removed_at IS NULL AND o.match_source = 'auto' AND o.matched_item_id IS NOT NULL"
  )
  fun observeStandIns(): Flow<List<StandInRow>>

  /** The typed items that stand in for a calendar event. */
  @Query("SELECT DISTINCT matched_item_id FROM calendar_occurrences WHERE match_source = 'auto' AND matched_item_id IS NOT NULL")
  fun observeMatchedItems(): Flow<List<Long>>

  @Query("SELECT * FROM calendars WHERE uid = :uid") suspend fun findByUid(uid: String): CalendarEntity?

  /** Forgets what was read last, so the next read takes the calendar in whole again. */
  @Query("UPDATE calendar_reads SET etag = NULL, last_modified = NULL, body_hash = NULL WHERE calendar_id = :id") suspend fun forgetRead(id: Long)
}

/** A typed item as matching reads it. */
data class OpenItemRow(val id: Long, val kind: String, val title: String, val dueDate: String, val dueTime: String?)

data class ItemStateRow(val id: Long, val done: Boolean, val canceled: Boolean)

/** A typed item as following its calendar event reads it. */
data class FollowItemRow(val id: Long, val title: String, val dueDate: String?, val done: Boolean, val canceled: Boolean, val recurrence: String?)

@Dao
interface RegularScheduleDao {
  @Query("SELECT * FROM regular_schedule WHERE removed_at IS NULL ORDER BY position, id") fun observeActive(): Flow<List<RegularEntryEntity>>

  @Query("SELECT * FROM regular_schedule WHERE removed_at IS NULL ORDER BY position, id") suspend fun active(): List<RegularEntryEntity>

  @Query("SELECT * FROM regular_schedule WHERE id = :id") suspend fun find(id: Long): RegularEntryEntity?

  @Insert suspend fun insert(entry: RegularEntryEntity): Long

  @Update suspend fun update(entry: RegularEntryEntity)

  @Query("UPDATE regular_schedule SET removed_at = :at WHERE id = :id AND removed_at IS NULL") suspend fun remove(id: Long, at: String): Int

  @Query("UPDATE regular_schedule SET removed_at = NULL WHERE id = :id") suspend fun restore(id: Long)
}
