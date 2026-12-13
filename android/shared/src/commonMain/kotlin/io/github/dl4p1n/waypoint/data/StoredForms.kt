package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.core.ItemKind
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.format
import kotlinx.datetime.format.char

/**
 * The database's text forms for dates and times, the PC's own, read and written with kotlinx-datetime: dates
 * "2026-11-14", times "15:30" and moments, in local time, "2026-11-14T15:30:00". The rows themselves keep only the
 * text, so both phones store exactly what the PC does. The Android app reads the same text with java.time (Formats).
 */
object StoredForms {
  private val time = LocalTime.Format { hour(); char(':'); minute() }

  private val moment =
    LocalDateTime.Format {
      date(LocalDate.Formats.ISO)
      char('T')
      hour()
      char(':')
      minute()
      char(':')
      second()
    }

  fun storeDate(date: LocalDate?): String? = date?.toString()

  fun readDate(text: String?): LocalDate? = text?.let(LocalDate::parse)

  fun storeTime(time: LocalTime?): String? = time?.format(this.time)

  fun readTime(text: String?): LocalTime? = text?.let { this.time.parse(it) }

  /** To the second: a fraction of a second is dropped, as on the PC. */
  fun storeMoment(moment: LocalDateTime?): String? = moment?.format(this.moment)

  fun readMoment(text: String?): LocalDateTime? = text?.let { this.moment.parse(it) }
}

/* A To do row's values as kotlinx-datetime and ItemKind, for code that reads ItemEntity in shared code. */

/** The item's kind, or null for one this phone doesn't know (the PC also has Note and Expense). */
val ItemEntity.itemKind: ItemKind? get() = ItemKind.entries.firstOrNull { it.name == kind }

val ItemEntity.dueOn: LocalDate? get() = StoredForms.readDate(dueDate)

val ItemEntity.dueAt: LocalTime? get() = StoredForms.readTime(dueTime)

val ItemEntity.endsAt: LocalTime? get() = StoredForms.readTime(endTime)

val ItemEntity.doneMoment: LocalDateTime? get() = StoredForms.readMoment(doneAt)

val ItemEntity.editedMoment: LocalDateTime? get() = StoredForms.readMoment(editedAt)

val ItemEntity.usualOn: LocalDate? get() = StoredForms.readDate(usualDate)
