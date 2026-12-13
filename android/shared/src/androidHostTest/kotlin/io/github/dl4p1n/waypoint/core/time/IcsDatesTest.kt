package io.github.dl4p1n.waypoint.core.time

import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalDateTime

/** IcsDates reads and writes the calendar's date forms exactly as java.time's formatters did on the phone. */
class IcsDatesTest {
  private val javaDate = DateTimeFormatter.ofPattern("uuuuMMdd")
  private val javaDateTime = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss")

  private fun javaDate(text: String) = runCatching { java.time.LocalDate.parse(text, javaDate) }.getOrNull()

  private fun javaDateTime(text: String) = runCatching { java.time.LocalDateTime.parse(text, javaDateTime) }.getOrNull()

  @Test
  fun everyMonthAndDayReadsAsJavaReadsIt() {
    val wrong = mutableListOf<String>()
    for (year in listOf(0, 1, 1999, 2000, 2024, 2026, 2100, 9999)) {
      for (month in 0..13) {
        for (day in 0..32) {
          val text = year.toString().padStart(4, '0') + month.toString().padStart(2, '0') + day.toString().padStart(2, '0')
          val ours = IcsDates.parseDate(text)?.toJavaLocalDate()
          if (ours != javaDate(text)) wrong += "$text: java ${javaDate(text)}, ours $ours"
        }
      }
    }
    assertEquals(emptyList(), wrong)
  }

  @Test
  fun timesReadAsJavaReadsThem() {
    val wrong = mutableListOf<String>()
    for (day in listOf("20261231", "20260228", "20240229", "20260231", "20261332", "99991231")) {
      for (hour in 0..25) {
        for ((minute, second) in listOf(0 to 0, 0 to 1, 1 to 0, 59 to 59, 60 to 0, 0 to 60)) {
          val text = day + "T" + listOf(hour, minute, second).joinToString("") { it.toString().padStart(2, '0') }
          val ours = IcsDates.parseDateTime(text)?.toJavaLocalDateTime()
          if (ours != javaDateTime(text)) wrong += "$text: java ${javaDateTime(text)}, ours $ours"
        }
      }
    }
    for (odd in listOf("20261231T1200", "20261231 120000", "2026123T120000", "20261231t120000", "+0261231T120000", "")) {
      if (IcsDates.parseDateTime(odd)?.toJavaLocalDateTime() != javaDateTime(odd)) wrong += odd
    }
    assertEquals(emptyList(), wrong)
  }

  @Test
  fun writtenAsJavaWritesThem() {
    for (text in listOf("00010101", "19991231", "20260101", "99991231")) {
      val date = IcsDates.parseDate(text)!!
      assertEquals(date.toJavaLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE), IcsDates.formatDate(date))
      val time = IcsDates.parseDateTime(text + "T235958")!!
      assertEquals(time.toJavaLocalDateTime().format(javaDateTime), IcsDates.formatDateTime(time))
    }
  }
}
