package io.github.dl4p1n.waypoint.core.calendar

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Reads every made-up calendar in shared/calendar/tests/ics and checks it against ics-vectors.json, one test per
 * fixture: the same files and expectations the PC parser must meet.
 */
@RunWith(Parameterized::class)
class IcsVectorsTest(private val fileName: String) {
  @Test
  fun reads_every_occurrence() {
    val fixture = file.fixtures.single { it.file == fileName }
    val parser = IcsParser(SharedFiles.rules, SharedFiles.windowsZones)

    val read = parser.read(SharedFiles.text("tests/${fixture.file}"), ZoneId.of(file.deviceTimeZone), Instant.parse(file.now))

    assertEquals("$fileName calendar name", fixture.calendarName, read.calendarName)
    assertEquals("$fileName unknown zones", fixture.unknownZones, read.unknownZones)
    assertEquals("$fileName partial repeats", fixture.partialRepeats, read.partialRepeats)
    val expected = fixture.occurrences.map { it.copy(note = null) }.sortedWith(order)
    val actual = read.occurrences.map { it.asVector() }.sortedWith(order)
    assertEquals("$fileName: ${fixture.note}", expected.joinToString("\n"), actual.joinToString("\n"))
  }

  companion object {
    private val file: IcsVectorFile by lazy {
      SharedFiles.json.decodeFromString(IcsVectorFile.serializer(), SharedFiles.text("tests/ics-vectors.json"))
    }
    private val order = compareBy<IcsOccurrenceVector>({ it.uid }, { it.occurrence })

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun files(): List<String> = file.fixtures.map { it.file }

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
