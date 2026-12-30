package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import kotlin.time.Instant

/**
 * For a calendar that gives its events new ids: a stored event the read no longer has goes on as the only new one with
 * its title and start, when it's the only such stored one too, so its row stays with its done mark and matched item. As
 * the PC's CarryToNewIds. [rows] are those stored rows by the new event's UID and occurrence, and [renamed] each old UID
 * with its new one, for the series' rules (SeriesCorrections.moveRules).
 */
class NewEventIds private constructor(val rows: Map<Pair<String, String>, OccurrenceEntity>, val renamed: List<Pair<String, String>>) {
  companion object {
    /** [read] is one whole read of a calendar, [stored] what it had, and [gone] those of them the read doesn't have. */
    fun of(read: List<OccurrenceEntity>, stored: Set<Pair<String, String>>, gone: List<OccurrenceEntity>): NewEventIds {
      if (gone.isEmpty()) return NewEventIds(emptyMap(), emptyList())
      val added = read.filter { (it.eventUid to it.occurrence) !in stored }.groupBy(::same)
      val rows = mutableMapOf<Pair<String, String>, OccurrenceEntity>()
      for ((same, old) in gone.groupBy(::same)) {
        val new = added[same]?.singleOrNull() ?: continue
        rows[new.eventUid to new.occurrence] = old.singleOrNull() ?: continue
      }
      return NewEventIds(rows, rows.map { (key, old) -> old.eventUid to key.first }.filter { it.first != it.second }.distinct())
    }

    private fun same(row: OccurrenceEntity) = row.title to (row.startAt?.let { Instant.parse(it).toString() } ?: row.date)
  }
}
