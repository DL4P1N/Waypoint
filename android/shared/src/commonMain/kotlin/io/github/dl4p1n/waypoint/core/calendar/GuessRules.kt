package io.github.dl4p1n.waypoint.core.calendar

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What kind of thing a calendar event is. Stored by name, as the PC stores it. */
@Serializable
enum class EventType { Class, Exam, Deadline, Shift, Appointment, Event }

/**
 * The guesser's rules, read from shared/calendar/runtime/rules.json, which the PC app reads too.
 * shared/calendar/README.md explains every part. Reading fails loudly on a missing or unknown field, as on the PC.
 */
@Serializable
data class GuessRules(
  val version: Int,
  val about: String? = null,
  /** Every type, in the order that breaks ties. */
  val types: List<EventType>,
  val threshold: Int,
  val confidencePerPoint: Int,
  val userRules: UserRuleConfidence,
  /** The type an unsure event takes when its calendar has no Usually type. */
  val fallback: EventType,
  val groupSuffix: String,
  val phrases: List<WordList>,
  val words: List<WordList>,
  val courseCode: CourseCodeRule,
  val shape: ShapeRules,
  val calendar: CalendarRules,
  val base: TypePoints,
) {
  companion object {
    private val strict = Json { ignoreUnknownKeys = false }

    fun fromJson(json: String): GuessRules = strict.decodeFromString(serializer(), json)
  }
}

@Serializable data class UserRuleConfidence(val series: Int, val title: Int)

/** Words or phrases that all give one type the same weight. */
@Serializable
data class WordList(
  val type: EventType,
  val weight: Int,
  val match: List<String>,
  val unlessTitleHas: List<String>? = null,
)

@Serializable
data class CourseCodeRule(
  val pattern: String,
  val datedTypes: List<EventType>,
  val datedPoints: Int,
  val classPoints: Int,
)

@Serializable data class TypePoints(val type: EventType, val points: Int)

@Serializable
data class ShapeRules(
  val deadlineLike: DeadlineLikeRule,
  val weeklyMeeting: WeeklyMeetingRule,
  val longBlock: LongBlockRule,
  val allDay: AllDayRule,
  val address: AddressRule,
  val videoLink: VideoLinkRule,
)

/** S1: a timed event with no length, or one that starts or ends at [lateTime]. */
@Serializable data class DeadlineLikeRule(val type: EventType, val points: Int, val lateTime: String)

/** S2: repeats weekly and lasts between the two lengths, inclusive. */
@Serializable
data class WeeklyMeetingRule(
  val type: EventType,
  val minMinutes: Int,
  val maxMinutes: Int,
  val points: Int,
  val pointsWithCourseCode: Int,
)

/** S3: a timed event lasting between the two lengths, inclusive. */
@Serializable
data class LongBlockRule(val type: EventType, val minMinutes: Int, val maxMinutes: Int, val points: Int)

/** S4: an all-day event when no dated type has points yet. */
@Serializable data class AllDayRule(val type: EventType, val points: Int, val multiDayPoints: Int)

/** S5: a one-off event whose location looks like a street address. */
@Serializable data class AddressRule(val type: EventType, val points: Int, val pattern: String)

/** S6: a video call link in the location or the start of the description. */
@Serializable
data class VideoLinkRule(val type: EventType, val points: Int, val descriptionChars: Int, val hosts: List<String>)

@Serializable
data class CalendarRules(
  val usuallyPoints: Int,
  val workCalendar: WorkCalendarRule,
  val holidayCalendar: HolidayCalendarRule,
)

/** C2: a timed event on a calendar whose name or host says it's for work. */
@Serializable
data class WorkCalendarRule(
  val type: EventType,
  val points: Int,
  val nameWords: List<String>,
  val hostContains: List<String>,
)

/** C3: any event on a calendar whose name says it holds holidays. */
@Serializable data class HolidayCalendarRule(val type: EventType, val points: Int, val nameWords: List<String>)

/** Windows zone names, as Outlook writes them in TZID, mapped to IANA names. From shared/calendar/runtime. */
@Serializable
data class WindowsZones(
  val version: Int,
  val about: String,
  val source: String,
  val license: String,
  val zones: Map<String, String>,
) {
  companion object {
    private val strict = Json { ignoreUnknownKeys = false }

    fun fromJson(json: String): WindowsZones = strict.decodeFromString(serializer(), json)
  }
}
