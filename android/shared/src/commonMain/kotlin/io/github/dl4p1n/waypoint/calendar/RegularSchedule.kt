package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** What the regular schedule form holds while it's being typed. [travel] is the box's text. */
data class ScheduleFields(
  val name: String = "",
  val type: EventType = EventType.Class,
  val days: Set<DayOfWeek> = emptySet(),
  val start: LocalTime? = null,
  val end: LocalTime? = null,
  val place: String = "",
  val travel: String = "",
  val leaveAlerts: Boolean = true,
  val planNight: Boolean = true,
  val startsOn: LocalDate? = null,
  val endsOn: LocalDate? = null,
) {
  companion object {
    fun of(entry: ScheduleEntry) =
      ScheduleFields(
        name = entry.name,
        type = entry.type,
        days = entry.days,
        start = entry.start,
        end = entry.end,
        place = entry.place.orEmpty(),
        travel = if (entry.travelMinutes == 0) "" else entry.travelMinutes.toString(),
        leaveAlerts = entry.leaveAlerts,
        planNight = entry.planNight,
        startsOn = entry.startsOn,
        endsOn = entry.endsOn,
      )
  }
}

/**
 * The regular schedule's rules and words, for both phones: anything that happens every week, typed by hand, with the
 * plan's wording (docs/design/general-calendar-plan.md 1.3 and 5) and the PC's limits (ClassSetup.cs): 30 entries, names
 * up to 80 characters, 0 to 240 minutes to get there. Android's ScheduleForm passes these on.
 */
object ScheduleRules {
  const val MAX_ENTRIES = 30
  const val MAX_NAME = 80
  const val MAX_TRAVEL = 240

  const val TITLE = "Regular schedule"
  const val EMPTY = "Nothing here yet. Add anything that happens every week, like a class, practice or a shift."
  const val ADD_TITLE = "Add to your schedule"
  const val ADD_BUTTON = "Add to your schedule"
  const val NAME_HINT = "Name, like CS 101 or Soccer practice"
  const val PLACE_HINT = "Place (optional)"
  const val TRAVEL_HINT = "Minutes to get there"
  const val DAYS = "Days"
  const val TYPE = "Type"
  const val STARTS = "Starts"
  const val ENDS = "Ends"
  const val TERM = "First and last day (optional)"
  const val FIRST_DAY = "First day"
  const val LAST_DAY = "Last day"
  const val CLEAR_TERM = "Clear the first and last day"
  const val NOT_SET = "not set"
  const val LEAVE = "Time to leave"
  const val PLAN_NIGHT = "Plan my night around it"
  const val NOTE =
    "Save keeps what's typed above. Time to leave comes before each one that has it turned on, earlier by the minutes " +
      "to get there. Changes are used straight away."
  /** Under the list in Settings, where there's no form to save. */
  const val LIST_NOTE =
    "Time to leave comes before each one that has it turned on, earlier by the minutes to get there. Work shifts get none, " +
      "since you work from home."
  const val WORK_NOTE = "Work shifts get no Time to leave, since you work from home."

  /** The types a regular entry can be (plan 1.3). Exams and deadlines come from a calendar or To do. */
  val TYPES = listOf(EventType.Class, EventType.Shift, EventType.Appointment, EventType.Event)

  fun changeTitle(name: String) = "Change $name"

  fun typeName(type: EventType): String =
    when (type) {
      EventType.Shift -> "Work shift"
      else -> type.name
    }

  /** "Mon". */
  fun dayShort(day: DayOfWeek): String = day.name.take(3).lowercase().replaceFirstChar { it.uppercase() }

  /** Whether the form offers Time to leave: never for a work shift, since the user works from home. */
  fun offersLeave(type: EventType) = type != EventType.Shift

  /**
   * What's wrong with [fields], in the PC's words, or null when it can be saved. [others] is how many other entries
   * there are already.
   */
  fun problem(fields: ScheduleFields, others: Int): String? {
    val name = fields.name.trim()
    val travel = travel(fields.travel)
    return when {
      others + 1 > MAX_ENTRIES -> "Keep it to $MAX_ENTRIES or fewer."
      name.isEmpty() -> "Give it a name, like CS 101 or Soccer practice."
      name.length > MAX_NAME -> "Keep the name under $MAX_NAME characters."
      fields.days.isEmpty() -> "Pick the days $name happens."
      fields.start == null || fields.end == null -> "Pick when $name starts and ends."
      fields.end <= fields.start -> "$name has to end after it starts."
      travel == null -> "Minutes to get there should be a whole number, like 15."
      travel !in 0..MAX_TRAVEL -> "Minutes to get there has to be between 0 and $MAX_TRAVEL."
      fields.startsOn != null && fields.endsOn != null && fields.endsOn < fields.startsOn -> "The last day has to come after the first day."
      else -> null
    }
  }

  /** Blank means 0. */
  fun travel(text: String): Int? = text.trim().ifEmpty { "0" }.toIntOrNull()

  /** The entry the fields save as. Call only once [problem] is null. Names and places are trimmed. */
  fun toEntry(fields: ScheduleFields, id: String): ScheduleEntry =
    ScheduleEntry(
      id = id,
      name = fields.name.trim(),
      type = fields.type,
      days = fields.days.sorted().toSet(),
      start = fields.start!!,
      end = fields.end!!,
      place = fields.place.trim().ifEmpty { null },
      travelMinutes = travel(fields.travel) ?: 0,
      leaveAlerts = offersLeave(fields.type) && fields.leaveAlerts,
      planNight = fields.planNight,
      startsOn = fields.startsOn,
      endsOn = fields.endsOn,
    )

  /** After a save: how many entries Waypoint now uses. */
  fun saved(count: Int): String =
    when (count) {
      0 -> "Saved. Your regular schedule is empty now."
      1 -> "Saved. Waypoint uses it straight away."
      else -> "Saved. Waypoint uses these $count straight away."
    }

  fun deleted(name: String) = "Deleted $name"

  /** "CS 101  Mon, Wed  9:00 AM to 10:15 AM  ABC 100", as the PC's ClassLabel. */
  fun label(entry: ScheduleEntry): String =
    listOfNotNull(entry.name, entry.days.sorted().joinToString(", ") { dayShort(it) }, "${TodoWords.time(entry.start)} to ${TodoWords.time(entry.end)}", entry.place)
      .joinToString("  ")

  /** The second line under a saved entry: its type, and its first and last day when it has them. */
  fun detail(entry: ScheduleEntry): String =
    listOfNotNull(
        typeName(entry.type),
        entry.startsOn?.let { "from ${TodoWords.day(it)}" },
        entry.endsOn?.let { "until ${TodoWords.day(it)}" },
        if (entry.leaveAlerts && entry.travelMinutes > 0) "leave ${entry.travelMinutes} minutes early" else null,
      )
      .joinToString("  ·  ")

  /** The days as the table keeps them: "Monday,Wednesday". */
  fun storeDays(days: Set<DayOfWeek>): String = days.sorted().joinToString(",") { it.name.lowercase().replaceFirstChar(Char::uppercase) }
}

/** What a save or a delete says. [undo] puts a deleted entry back. */
class ScheduleSaved(val text: String, val ok: Boolean = true, val undo: (suspend () -> Unit)? = null)

/** The regular schedule's rows, read and written the same way on both phones. They sync like any other record. */
class ScheduleStore(private val db: WaypointDatabase, private val clock: () -> LocalDateTime) {
  fun observeEntries(): Flow<List<Pair<Long, ScheduleEntry>>> =
    db.regularSchedule().observeActive().map { rows -> rows.mapNotNull { row -> row.toEntry()?.let { row.id to it } } }

  suspend fun entry(id: Long): ScheduleEntry? = db.regularSchedule().find(id)?.takeIf { it.removedAt == null }?.toEntry()

  /** Saves a new entry, or changes entry [id]. The reply is the form's problem when it can't be saved. */
  suspend fun save(fields: ScheduleFields, id: Long? = null): ScheduleSaved {
    val dao = db.regularSchedule()
    val active = dao.active()
    ScheduleRules.problem(fields, active.count { it.id != id })?.let { return ScheduleSaved(it, ok = false) }
    val entry = ScheduleRules.toEntry(fields, id?.toString() ?: "")
    val row =
      (id?.let { dao.find(it) } ?: RegularEntryEntity(name = "", type = "", days = "", startTime = "", endTime = "", position = (active.maxOfOrNull { it.position } ?: -1) + 1, addedAt = StoredForms.storeMoment(clock())!!))
        .copy(
          name = entry.name,
          type = entry.type.name,
          place = entry.place,
          days = ScheduleRules.storeDays(entry.days),
          startTime = StoredForms.storeTime(entry.start)!!,
          endTime = StoredForms.storeTime(entry.end)!!,
          travelMinutes = entry.travelMinutes,
          leaveAlerts = entry.leaveAlerts,
          planNight = entry.planNight,
          startsOn = entry.startsOn?.toString(),
          endsOn = entry.endsOn?.toString(),
        )
    if (row.id == 0L) dao.insert(row) else dao.update(row)
    return ScheduleSaved(ScheduleRules.saved(dao.active().size))
  }

  suspend fun delete(id: Long): ScheduleSaved {
    val dao = db.regularSchedule()
    val row = dao.find(id) ?: return ScheduleSaved("", ok = false)
    dao.remove(id, StoredForms.storeMoment(clock())!!)
    return ScheduleSaved(ScheduleRules.deleted(row.name), undo = { dao.restore(id) })
  }
}
