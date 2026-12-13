package io.github.dl4p1n.waypoint.core

/**
 * A course group found in one of a calendar's shown events from today on, as the calendar wrote it ("CS 220 - Fall").
 * The calendar DAO reads these, so it lives beside the shared database.
 */
data class CalendarGroup(val calendarId: Long, val group: String)
