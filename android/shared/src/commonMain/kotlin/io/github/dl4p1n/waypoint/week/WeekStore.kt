package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.calendar.toEntry
import io.github.dl4p1n.waypoint.calendar.toInfo
import io.github.dl4p1n.waypoint.calendar.toStored
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.calendar.IcsParser
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.observeTodoFilters
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * What the Week page reads from the shared database, and its one write, for a phone that uses the shared code (the
 * iPhone so far). It reads what the Android app's WeekViewModel reads through TodoRepository, ScheduleRepository and
 * FilterRepository: To do's items, the regular schedule, the calendars and their stored occurrences (which reach the
 * iPhone from the PC through sync, so nothing here reads a calendar link), and To do's filters.
 *
 * [courseCode] is the shared rules' course code pattern (shared/calendar/runtime/rules.json), which tells a regular
 * class and the same class in a calendar apart. [clock] is the phone's local time and [zone] its time zone, passed in
 * so nothing here reads the clock on its own. [itemDone] marks a typed item done or open again, for Done on a calendar
 * event that shows as one (plan 2.5); by default it's To do's own finish and reopen, as on Android. [sendDone] hears of
 * Done on a calendar event first, with when it was done: the iPhone's events are the PC's, so it goes back to the PC
 * ([io.github.dl4p1n.waypoint.calendar.SyncedEvents]).
 */
class WeekStore(
  private val db: WaypointDatabase,
  private val courseCode: Regex,
  private val clock: () -> LocalDateTime,
  private val zone: () -> TimeZone,
  private val itemDone: suspend (itemId: Long, done: Boolean) -> Unit = todoDone(TodoStore(db, clock)),
  private val sendDone: suspend (occurrenceId: Long, done: Boolean, at: String?) -> Unit = { _, _, _ -> },
) {
  constructor(
    db: WaypointDatabase,
    rules: GuessRules,
    clock: () -> LocalDateTime,
    zone: () -> TimeZone,
    sendDone: suspend (occurrenceId: Long, done: Boolean, at: String?) -> Unit = { _, _, _ -> },
  ) : this(db, Regex(rules.courseCode.pattern), clock, zone, sendDone = sendDone)

  /** The phone's local time, as this store sees it. */
  fun now(): LocalDateTime = clock()

  /** To do's items: open ones, and done ones from the last two days, which still show crossed out. */
  fun observeItems(): Flow<List<ItemEntity>> {
    val since = now().date.minus(2, DateTimeUnit.DAY)
    return db.items().observeList(StoredForms.storeDate(since)!!, StoredForms.storeMoment(LocalDateTime(since, LocalTime(0, 0)))!!)
  }

  /** The regular schedule, each entry with its row id as its id. Rows another device wrote that can't be read are left out. */
  fun observeEntries(): Flow<List<ScheduleEntry>> = db.regularSchedule().observeActive().map { rows -> rows.mapNotNull { it.toEntry() } }

  /** The calendars in use, in Settings -> Schedule order. */
  fun observeCalendars(): Flow<List<CalendarInfo>> = db.calendars().observeActive().map { rows -> rows.map { it.toInfo() } }

  /** The shown occurrences from [first] to [last]: not hidden, and not the same as one in a calendar higher in the list. */
  fun observeOccurrences(first: LocalDate, last: LocalDate): Flow<List<StoredOccurrence>> =
    db.calendars().observeBetween(first.toString(), last.toString()).map { rows -> rows.map { it.toStored() } }

  /** To do's filters, calendars and their groups included, in the column's order. */
  fun observeFilters(): Flow<List<TodoFilter>> = observeTodoFilters(db, now().date)

  /** The regular schedule and the calendars' classes, shifts, appointments and exams, joined. */
  fun commitments(entries: List<ScheduleEntry>, calendars: List<CalendarInfo>, occurrences: List<StoredOccurrence>): Commitments {
    val byId = calendars.associateBy { it.id }
    return Commitments.of(entries, occurrences, byId, zone(), courseCode)
  }

  /**
   * Everything the user has to be at from [from] on, as the Android app's ScheduleRepository.observeCommitments reads it
   * for Home's next figure: the regular schedule and the stored occurrences from the day before [from] to as far as a
   * calendar is read ahead, and the weeks before that tell whether a calendar canceled or moved a class
   * ([Commitments.LOOK_DAYS]).
   */
  fun observeCommitments(from: LocalDate): Flow<Commitments> =
    combine(observeEntries(), observeCalendars(), observeOccurrences(from.minus(Commitments.LOOK_DAYS + 1, DateTimeUnit.DAY), from.plus((IcsParser.WINDOW_DAYS_AFTER + 1).toInt(), DateTimeUnit.DAY))) {
      entries,
      calendars,
      occurrences ->
      commitments(entries, calendars, occurrences)
    }

  /**
   * The week from [start] (a Sunday), worked out again whenever a row changes or [times] gives a new time, under the
   * filter with id [filterId], or All when it's null or gone. A day either side is read too, so an event that crosses
   * midnight in the user's zone isn't lost, and the weeks either side that tell whether a calendar canceled or moved a
   * class ([Commitments.LOOK_DAYS]); [WeekSources.build] draws only the week's own.
   */
  fun observeWeek(start: LocalDate, filterId: Long? = null, times: Flow<LocalDateTime> = flowOf(now())): Flow<WeekView> =
    observeWeek(start, flowOf(filterId), times)

  fun observeWeek(start: LocalDate, filterId: Flow<Long?>, times: Flow<LocalDateTime>): Flow<WeekView> {
    val parts =
      combine(observeEntries(), observeCalendars(), observeOccurrences(start.minus(Commitments.LOOK_DAYS + 1, DateTimeUnit.DAY), start.plus(Commitments.LOOK_DAYS + 7, DateTimeUnit.DAY))) { entries, calendars, occurrences ->
        Triple(entries, calendars, occurrences)
      }
    return combine(observeItems(), parts, times, observeFilters(), filterId) { items, (entries, calendars, occurrences), time, filters, picked ->
      val filter = filters.firstOrNull { it.id == picked }
      WeekSources.build(start, items, commitments(entries, calendars, occurrences), occurrences, time, zone(), filter = filter, filters = filters)
    }
  }

  /** Done, or open again, for a calendar deadline, exam, appointment or event. Done on either side of a match marks both. */
  suspend fun setDone(occurrenceId: Long, done: Boolean) {
    val at = if (done) StoredForms.storeMoment(now()) else null
    sendDone(occurrenceId, done, at)
    db.calendars().setDone(occurrenceId, done, at)
    db.calendars().occurrence(occurrenceId)?.takeIf { it.matchSource == OccurrenceEntity.MATCH_AUTO }?.matchedItemId?.let { itemDone(it, done) }
  }

  /** Done, or open again, for a typed item on the Week page. */
  suspend fun setItemDone(itemId: Long, done: Boolean) = itemDone(itemId, done)

  private companion object {
    fun todoDone(todo: TodoStore): suspend (Long, Boolean) -> Unit = { id, done -> if (done) todo.finish(id) else todo.reopen(id) }
  }
}
