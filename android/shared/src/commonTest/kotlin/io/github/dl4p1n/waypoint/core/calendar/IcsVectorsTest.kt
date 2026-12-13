package io.github.dl4p1n.waypoint.core.calendar

import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlin.test.assertEquals
import kotlin.test.Test

/**
 * Reads every made-up calendar in shared/calendar/tests/ics and checks it against ics-vectors.json: the same files and
 * expectations the PC parser must meet. Runs on the JVM and on the iPhone simulator.
 */
class IcsVectorsTest {
  @Test
  fun every_fixture_reads_every_occurrence() {
    val failures = file.fixtures.mapNotNull { fixture -> runCatching { check(fixture.file) }.exceptionOrNull()?.let { "${fixture.file}: ${it.message}" } }
    assertEquals(emptyList(), failures)
  }

  private fun check(fileName: String) {
    val fixture = file.fixtures.single { it.file == fileName }
    val parser = IcsParser(SharedFiles.rules, SharedFiles.windowsZones)

    val read = parser.read(SharedFiles.text("tests/${fixture.file}"), TimeZone.of(file.deviceTimeZone), Instant.parse(file.now))

    assertEquals(fixture.calendarName, read.calendarName, "$fileName calendar name")
    assertEquals(fixture.unknownZones, read.unknownZones, "$fileName unknown zones")
    assertEquals(fixture.partialRepeats, read.partialRepeats, "$fileName partial repeats")
    val expected = fixture.occurrences.map { it.copy(note = null) }.sortedWith(order)
    val actual = read.occurrences.map { it.asVector() }.sortedWith(order)
    assertEquals(expected.joinToString("\n"), actual.joinToString("\n"), "$fileName: ${fixture.note}")
  }

  companion object {
    private val file: IcsVectorFile by lazy {
      SharedFiles.json.decodeFromString(IcsVectorFile.serializer(), SharedFiles.text("tests/ics-vectors.json"))
    }
    private val order = compareBy<IcsOccurrenceVector>({ it.uid }, { it.occurrence })

    private fun CalendarOccurrence.asVector() = IcsOccurrenceVector(
      uid = uid,
      occurrence = occurrence,
      title = title,
      group = group,
      allDay = allDay,
      start = start?.toString(),
      end = end?.toString(),
      date = date.toString(),
      endDate = endDate?.toString(),
      location = location,
      description = description,
      repeats = repeats,
    )
  }
}

@Serializable
data class IcsVectorFile(
  val version: Int,
  val about: String,
  val deviceTimeZone: String,
  val now: String,
  val windowStart: String,
  val windowEnd: String,
  val fixtures: List<IcsFixture>,
)

@Serializable
data class IcsFixture(
  val file: String,
  val calendarName: String?,
  val unknownZones: List<String>,
  val partialRepeats: Boolean,
  val note: String,
  val occurrences: List<IcsOccurrenceVector>,
)

@Serializable
data class IcsOccurrenceVector(
  val uid: String,
  val occurrence: String,
  val title: String,
  val group: String?,
  val allDay: Boolean,
  val start: String?,
  val end: String?,
  val date: String,
  val endDate: String?,
  val location: String?,
  val description: String?,
  val repeats: Boolean,
  val note: String? = null,
)
