package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

/**
 * Typed items and calendar events that are the same (plan 2.5), kept on the shared database for both phones, so To do
 * and Week show one row: the typed one. What counts as the same is [matching]'s. [clock] is the phone's local time.
 */
class EventMatches(
  private val db: WaypointDatabase,
  private val matching: CalendarMatching,
  private val clock: () -> LocalDateTime,
  private val zone: () -> TimeZone,
) {
  private val lock = Mutex()

  /** The typed items that stand in for a calendar event, for Not the same in their menu. */
  fun observeMatchedItems(): Flow<Set<Long>> = db.calendars().observeMatchedItems().map { it.toSet() }

  /**
   * Matches open typed items to calendar events they're the same as. A match whose item went (deleted or canceled) is
   * let go, and Done on the typed item marks the event too. Run after the events change and whenever the items do.
   */
  suspend fun matchTypedItems() {
    lock.withLock {
      val dao = db.calendars()
      val matched = dao.matched()
      if (matched.isNotEmpty()) {
        val states = matched.mapNotNull { it.matchedItemId }.distinct().chunked(500).flatMap { dao.itemStates(it) }.associateBy { it.id }
        for (o in matched) {
          val state = o.matchedItemId?.let { states[it] }
          if (state == null || state.canceled) dao.clearMatch(o.id)
          else if (state.done != o.done) dao.setDone(o.id, state.done, if (state.done) StoredForms.storeMoment(clock()) else null)
        }
      }
      val from = clock().date.minus(CalendarMatching.MATCH_DAYS_BACK, DateTimeUnit.DAY).toString()
      val items =
        dao.openItems(from).mapNotNull { row ->
          val kind = ItemKind.entries.firstOrNull { it.name == row.kind } ?: return@mapNotNull null
          MatchItem(row.id, kind, row.title, LocalDate.parse(row.dueDate), StoredForms.readTime(row.dueTime))
        }
      if (items.isEmpty()) return@withLock
      val zone = zone()
      val events =
        dao.matchable(from).mapNotNull { o ->
          val type = EventType.entries.firstOrNull { it.name == o.type } ?: return@mapNotNull null
          val start = o.startAt?.let { Instant.parse(it).toLocalDateTime(zone) }
          MatchEvent(o.id, type, o.title, start?.date ?: LocalDate.parse(o.date), start?.time)
        }
      for ((eventId, itemId) in matching.match(items, events)) dao.setMatch(eventId, itemId)
    }
  }

  /** Not the same: the typed item and the calendar event show on their own, for good. False when they weren't matched. */
  suspend fun notTheSame(itemId: Long): Boolean = db.calendars().refuseMatch(itemId) > 0
}
