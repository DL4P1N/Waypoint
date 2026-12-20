package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus

/**
 * A few made-up items around [today], for a test launch's screenshots (the iPhone's -waypointDemo launch argument):
 * one overdue, a deadline and an event today, one tomorrow, one with no date, and one done today, so every heading
 * and mark shows. Nothing here is anyone's real data.
 */
object TodoDemo {
  fun items(today: LocalDate): List<ItemEntity> {
    fun day(offset: Int) = StoredForms.storeDate(today.plus(offset, DateTimeUnit.DAY))
    val doneAt = StoredForms.storeMoment(LocalDateTime(today, LocalTime(8, 15)))
    return listOf(
      ItemEntity(kind = ItemKind.Task.name, title = "Return the library books", dueDate = day(-1)),
      ItemEntity(kind = ItemKind.Deadline.name, title = "Lab report for Chemistry", dueDate = day(0), dueTime = "23:59"),
      ItemEntity(kind = ItemKind.Event.name, title = "Study group", dueDate = day(0), dueTime = "14:30", endTime = "16:00"),
      ItemEntity(kind = ItemKind.Task.name, title = "Take out the recycling", dueDate = day(0), done = true, doneAt = doneAt),
      ItemEntity(kind = ItemKind.Exam.name, title = "Calculus midterm", dueDate = day(2), dueTime = "10:00"),
      ItemEntity(kind = ItemKind.Task.name, title = "Water the plants", dueDate = day(1), recurrence = "Week/1/"),
      ItemEntity(kind = ItemKind.Task.name, title = "Pick a birthday present for Sam"),
    )
  }

  /** A made-up daily dose at 8 PM, for a test launch's To do and notifications (-waypointDoseDemo). */
  fun dose(today: LocalDate): ItemEntity =
    ItemEntity(kind = ItemKind.Reminder.name, title = "Made-up vitamin", dueDate = StoredForms.storeDate(today), dueTime = "20:00", recurrence = "Day/1/", dose = true)
}
