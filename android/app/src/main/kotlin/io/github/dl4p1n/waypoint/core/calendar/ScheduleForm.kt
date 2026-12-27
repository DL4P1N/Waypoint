package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.ScheduleFields
import io.github.dl4p1n.waypoint.calendar.ScheduleRules
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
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
  /** The same fields in the shared form's dates and times, which is where the rules are. */
  fun toFields() =
    ScheduleFields(
      name = name,
      type = type,
      days = days.map { it.toKotlinDayOfWeek() }.toSet(),
      start = start?.toKotlinLocalTime(),
      end = end?.toKotlinLocalTime(),
      place = place,
      travel = travel,
      leaveAlerts = leaveAlerts,
      planNight = planNight,
      startsOn = startsOn?.toKotlinLocalDate(),
      endsOn = endsOn?.toKotlinLocalDate(),
    )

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
 * The regular schedule's form, in Android's dates and times. The rules and the words are the shared [ScheduleRules],
 * which the iPhone uses too.
 */
object ScheduleForm {
  const val MAX_ENTRIES = ScheduleRules.MAX_ENTRIES
  const val MAX_NAME = ScheduleRules.MAX_NAME
  const val MAX_TRAVEL = ScheduleRules.MAX_TRAVEL
  const val TITLE = ScheduleRules.TITLE
  const val EMPTY = ScheduleRules.EMPTY
  const val ADD_TITLE = ScheduleRules.ADD_TITLE
  const val ADD_BUTTON = ScheduleRules.ADD_BUTTON
  const val NAME_HINT = ScheduleRules.NAME_HINT
  const val PLACE_HINT = ScheduleRules.PLACE_HINT
  const val TRAVEL_HINT = ScheduleRules.TRAVEL_HINT
  const val DAYS = ScheduleRules.DAYS
  const val TYPE = ScheduleRules.TYPE
  const val STARTS = ScheduleRules.STARTS
  const val ENDS = ScheduleRules.ENDS
  const val TERM = ScheduleRules.TERM
  const val FIRST_DAY = ScheduleRules.FIRST_DAY
  const val LAST_DAY = ScheduleRules.LAST_DAY
  const val LEAVE = ScheduleRules.LEAVE
  const val PLAN_NIGHT = ScheduleRules.PLAN_NIGHT
  const val NOTE = ScheduleRules.NOTE
  const val LIST_NOTE = ScheduleRules.LIST_NOTE
  const val WORK_NOTE = ScheduleRules.WORK_NOTE

  val TYPES = ScheduleRules.TYPES

  fun changeTitle(name: String) = ScheduleRules.changeTitle(name)

  fun typeName(type: EventType): String = ScheduleRules.typeName(type)

  fun dayShort(day: DayOfWeek): String = ScheduleRules.dayShort(day.toKotlinDayOfWeek())

  fun offersLeave(type: EventType) = ScheduleRules.offersLeave(type)

  fun problem(draft: ScheduleDraft, others: Int): String? = ScheduleRules.problem(draft.toFields(), others)

  fun travel(text: String): Int? = ScheduleRules.travel(text)

  fun toEntry(draft: ScheduleDraft, id: String): ScheduleEntry = ScheduleRules.toEntry(draft.toFields(), id)

  fun saved(count: Int): String = ScheduleRules.saved(count)

  fun deleted(name: String) = ScheduleRules.deleted(name)

  fun label(entry: ScheduleEntry): String = ScheduleRules.label(entry)

  fun detail(entry: ScheduleEntry): String = ScheduleRules.detail(entry)
}
