package io.github.dl4p1n.waypoint.core.calendar

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Runs the guesser over every case in shared/calendar/tests/guess-vectors.json, one test per case, as the PC does. */
@RunWith(Parameterized::class)
class GuessVectorsTest(private val id: String) {
  @Test
  fun gets_its_expected_type() {
    val case = file.cases.single { it.id == id }
    val calendar = file.calendars.getValue(case.calendar)
    val zone = ZoneId.of(file.timeZone)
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
    assertEquals(
      "$id: ${case.note}",
      listOf(expect.type, expect.guess, expect.confidence, expect.source),
      listOf(result.type, result.guess, result.confidence, result.source.name.lowercase()),
    )
  }

  companion object {
    private val file: GuessVectorFile by lazy {
      SharedFiles.json.decodeFromString(GuessVectorFile.serializer(), SharedFiles.text("tests/guess-vectors.json"))
    }

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun ids(): List<String> = file.cases.map { it.id }

    /** Local wall times in the vector file's zone. An all-day value is the date's midnight there. */
    private fun at(text: String, allDay: Boolean, zone: ZoneId): ZonedDateTime =
      if (allDay) LocalDate.parse(text).atStartOfDay(zone) else LocalDateTime.parse(text).atZone(zone)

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
      assertTrue(case.id, case.calendar in file.calendars)
      assertTrue(case.id, case.note.isNotBlank())
      val expect = case.expect
      when (expect.source) {
        "user" -> assertEquals(case.id, listOf(rules.userRules.series, expect.guess), listOf(expect.confidence, expect.type))
        "title" -> assertEquals(case.id, listOf(rules.userRules.title, expect.guess), listOf(expect.confidence, expect.type))
        else -> {
          val unsureType = file.calendars.getValue(case.calendar).usually ?: rules.fallback
          assertEquals(case.id, if (expect.confidence >= rules.threshold) expect.guess else unsureType, expect.type)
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
      assertTrue("A missing or unknown field must fail", failed)
    }
  }

  @Test
  fun windows_zone_names_map_to_zones_java_knows() {
    val zones = SharedFiles.windowsZones.zones
    assertEquals("America/New_York", zones["Eastern Standard Time"])
    assertEquals("America/Chicago", zones["Central Standard Time"])
    assertTrue(zones.size > 100)
    for ((name, zone) in zones) assertTrue("$name: $zone", runCatching { ZoneId.of(zone) }.isSuccess)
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
