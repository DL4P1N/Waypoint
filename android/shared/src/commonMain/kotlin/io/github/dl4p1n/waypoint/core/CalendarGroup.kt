package io.github.dl4p1n.waypoint.core

/**
 * A course group found in one of a calendar's shown events from today on, as the calendar wrote it ("CS 220 - Fall").
 * The calendar DAO reads these, so they live beside the shared database.
 */
data class CalendarGroup(val calendarId: Long, val group: String)

/** One auto match as read: the typed item, the event's calendar and group, and the calendar's place in the list. */
data class StandInRow(val itemId: Long, val calendarId: Long, val group: String?, val position: Int)
