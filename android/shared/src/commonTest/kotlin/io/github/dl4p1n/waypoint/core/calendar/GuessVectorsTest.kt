package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.ZonedTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

/** Runs the guesser over every case in shared/calendar/tests/guess-vectors.json, as the PC does. */
class GuessVectorsTest {
  @Test
  fun every_case_gets_its_expected_type() {
    val failures = file.cases.mapNotNull { case -> runCatching { check(case.id) }.exceptionOrNull()?.let { "${case.id}: ${it.message}" } }
    assertEquals(emptyList(), failures)
  }

  private fun check(id: String) {
    val case = file.cases.single { it.id == id }
    val calendar = file.calendars.getValue(case.calendar)
    val zone = TimeZone.of(file.timeZone)
    val event = case.event
    val guessEvent = GuessEvent(
      uid = event.uid,
      title = event.title,
      start = at(event.start, event.allDay, zone),
      end = event.end?.let { at(it, event.allDay, zone) },
      allDay = event.allDay,
      rrule = event.rrule,
      location = event.location,
      description = event.description,
      seenWeekly = event.seenWeekly,
    )
    val rules = case.rules.map { TypeRule(it.scope.toScope(), it.key, it.type, it.hidden) }

    val result = SharedFiles.guesser.guess(guessEvent, GuessCalendar(calendar.name, calendar.host, calendar.usually), rules)

    val expect = case.expect
    assertEquals(listOf(expect.type, expect.guess, expect.confidence, expect.source), listOf(result.type, result.guess, result.confidence, result.source.name.lowercase()), "$id: ${case.note}")
  }

  companion object {
    private val file: GuessVectorFile by lazy {
      SharedFiles.json.decodeFromString(GuessVectorFile.serializer(), SharedFiles.text("tests/guess-vectors.json"))
    }

    /** Local wall times in the vector file's zone. An all-day value is the date's midnight there. */
    private fun at(text: String, allDay: Boolean, zone: TimeZone): ZonedTime =
      if (allDay) ZonedTime.startOfDay(LocalDate.parse(text), zone) else ZonedTime.of(LocalDateTime.parse(text), zone)

    private fun String.toScope() = when (this) {
      "series" -> TypeRuleScope.Series
      "title" -> TypeRuleScope.Title
      else -> error("Unknown rule scope $this")
    }
  }
}

/** The vector file's shape checks, alongside the per-case loop. */
class GuessVectorFileTest {
  @Test
  fun every_case_is_well_formed() {
    val file = SharedFiles.json.decodeFromString(GuessVectorFile.serializer(), SharedFiles.text("tests/guess-vectors.json"))
    val rules = SharedFiles.rules
    assertEquals(1, file.version)
    assertEquals(file.cases.size, file.cases.map { it.id }.distinct().size)
    assertEquals((1..44).toList(), file.cases.mapNotNull { it.planRow }.sorted())
    assertTrue(file.cases.size >= 80)
    for (case in file.cases) {
      assertTrue(case.calendar in file.calendars, case.id)
      assertTrue(case.note.isNotBlank(), case.id)
      val expect = case.expect
      when (expect.source) {
        "user" -> assertEquals(listOf(rules.userRules.series, expect.guess), listOf(expect.confidence, expect.type), case.id)
        "title" -> assertEquals(listOf(rules.userRules.title, expect.guess), listOf(expect.confidence, expect.type), case.id)
        else -> {
          val unsureType = file.calendars.getValue(case.calendar).usually ?: rules.fallback
          assertEquals(if (expect.confidence >= rules.threshold) expect.guess else unsureType, expect.type, case.id)
        }
      }
    }
  }

  @Test
  fun the_rules_file_reads_strictly() {
    val text = SharedFiles.text("runtime/rules.json")
    val rules = GuessRules.fromJson(text)
    assertEquals(EventType.entries.toSet(), rules.types.toSet())
    assertEquals(EventType.entries.size, rules.types.size)
    for (list in rules.phrases) {
      for (phrase in list.match) assertEquals(phrase, EventGuesser.tokens(phrase).joinToString(" "))
    }
    val bad = listOf(
      text.replace("\"threshold\"", "\"treshold\""),
      text.replace("\"lateTime\": \"23:59\"", "\"late\": \"23:59\""),
    )
    for (broken in bad) {
      val failed = runCatching { GuessRules.fromJson(broken) }.isFailure
      assertTrue(failed, "A missing or unknown field must fail")
    }
  }

  @Test
  fun windows_zone_names_map_to_zones_this_platform_knows() {
    val zones = SharedFiles.windowsZones.zones
    assertEquals("America/New_York", zones["Eastern Standard Time"])
    assertEquals("America/Chicago", zones["Central Standard Time"])
    assertTrue(zones.size > 100)
    for ((name, zone) in zones) assertTrue(runCatching { TimeZone.of(zone) }.isSuccess, "$name: $zone")
  }
}

@Serializable
data class GuessVectorFile(
  val version: Int,
  val about: String,
  val timeZone: String,
  val calendars: Map<String, VectorCalendar>,
  val cases: List<GuessCase>,
)

@Serializable data class VectorCalendar(val name: String, val host: String, val usually: EventType? = null)

@Serializable
data class GuessCase(
  val id: String,
  val calendar: String,
  val note: String,
  val event: VectorEvent,
  val rules: List<VectorRule>,
  val expect: Expectation,
  val planRow: Int? = null,
)

@Serializable
data class VectorEvent(
  val uid: String,
  val title: String,
  val start: String,
  val end: String?,
  val allDay: Boolean,
  val rrule: String?,
  val location: String?,
  val description: String? = null,
  val seenWeekly: Boolean = false,
)

@Serializable data class VectorRule(val scope: String, val key: String, val type: EventType?, val hidden: Boolean = false)

@Serializable data class Expectation(val type: EventType, val guess: EventType, val confidence: Int, val source: String)
