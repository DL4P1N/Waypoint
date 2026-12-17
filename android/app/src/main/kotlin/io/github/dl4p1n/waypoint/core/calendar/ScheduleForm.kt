package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.Formats
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.datetime.toJavaDayOfWeek
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinDayOfWeek
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalTime

/** What the regular schedule form holds while it's being typed. [travel] is the box's text. */
data class ScheduleDraft(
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
      ScheduleDraft(
        name = entry.name,
        type = entry.type,
        days = entry.days.map { it.toJavaDayOfWeek() }.toSet(),
        start = entry.start.toJavaLocalTime(),
        end = entry.end.toJavaLocalTime(),
        place = entry.place.orEmpty(),
        travel = if (entry.travelMinutes == 0) "" else entry.travelMinutes.toString(),
        leaveAlerts = entry.leaveAlerts,
        planNight = entry.planNight,
        startsOn = entry.startsOn?.toJavaLocalDate(),
        endsOn = entry.endsOn?.toJavaLocalDate(),
      )
  }
}

/**
 * The regular schedule's form: anything that happens every week, typed by hand. It replaces the PC's Classes form, with
 * the plan's wording (docs/design/general-calendar-plan.md 1.3 and 5) and the PC's limits (ClassSetup.cs): 30 entries, names
 * up to 80 characters, 0 to 240 minutes to get there.
 */
object ScheduleForm {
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

  fun dayShort(day: DayOfWeek): String = day.getDisplayName(TextStyle.SHORT, Locale.US)

  /** Whether the form offers Time to leave: never for a work shift, since the user works from home. */
  fun offersLeave(type: EventType) = type != EventType.Shift

  /**
   * What's wrong with [draft], in the PC's words, or null when it can be saved. [others] is how many other entries
   * there are already.
   */
  fun problem(draft: ScheduleDraft, others: Int): String? {
    val name = draft.name.trim()
    return when {
      others + 1 > MAX_ENTRIES -> "Keep it to $MAX_ENTRIES or fewer."
      name.isEmpty() -> "Give it a name, like CS 101 or Soccer practice."
      name.length > MAX_NAME -> "Keep the name under $MAX_NAME characters."
      draft.days.isEmpty() -> "Pick the days $name happens."
      draft.start == null || draft.end == null -> "Pick when $name starts and ends."
      !draft.end.isAfter(draft.start) -> "$name has to end after it starts."
      travel(draft.travel) == null -> "Minutes to get there should be a whole number, like 15."
      travel(draft.travel)!! !in 0..MAX_TRAVEL -> "Minutes to get there has to be between 0 and $MAX_TRAVEL."
      draft.startsOn != null && draft.endsOn != null && draft.endsOn.isBefore(draft.startsOn) -> "The last day has to come after the first day."
      else -> null
    }
  }

  /** Blank means 0. */
  fun travel(text: String): Int? = text.trim().ifEmpty { "0" }.toIntOrNull()

  /** The entry the draft saves as. Call only once [problem] is null. Names and places are trimmed, days kept in order. */
  fun toEntry(draft: ScheduleDraft, id: String): ScheduleEntry =
    ScheduleEntry(
      id = id,
      name = draft.name.trim(),
      type = draft.type,
      days = draft.days.sorted().map { it.toKotlinDayOfWeek() }.toSet(),
      start = draft.start!!.toKotlinLocalTime(),
      end = draft.end!!.toKotlinLocalTime(),
      place = draft.place.trim().ifEmpty { null },
      travelMinutes = travel(draft.travel) ?: 0,
      leaveAlerts = offersLeave(draft.type) && draft.leaveAlerts,
      planNight = draft.planNight,
      startsOn = draft.startsOn?.toKotlinLocalDate(),
      endsOn = draft.endsOn?.toKotlinLocalDate(),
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
    listOfNotNull(
        entry.name,
        entry.days.sorted().joinToString(", ") { dayShort(it.toJavaDayOfWeek()) },
        "${Formats.time(entry.start.toJavaLocalTime())} to ${Formats.time(entry.end.toJavaLocalTime())}",
        entry.place,
      )
      .joinToString("  ")

  /** The second line under a saved entry: its type, and its first and last day when it has them. */
  fun detail(entry: ScheduleEntry): String =
    listOfNotNull(
        typeName(entry.type),
        entry.startsOn?.let { "from ${Formats.day(it.toJavaLocalDate())}" },
        entry.endsOn?.let { "until ${Formats.day(it.toJavaLocalDate())}" },
        if (entry.leaveAlerts && entry.travelMinutes > 0) "leave ${entry.travelMinutes} minutes early" else null,
      )
      .joinToString("  ·  ")
}
