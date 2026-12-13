package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.PlannedReminder
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.StoredReminder

/*
 * The shared To do rows (Entities.kt in the shared module) as the Android app reads them, with java.time. The rows
 * keep the PC's text forms, so these only read and write text: due_date "yyyy-MM-dd", due_time "HH:mm" and moments
 * as local "yyyy-MM-ddTHH:mm:ss" (Formats).
 */

fun ItemEntity.toItem() =
  Item(
    id = id,
    kind = ItemKind.valueOf(kind),
    title = title,
    dueDate = Formats.readDate(dueDate),
    dueTime = Formats.readTime(dueTime),
    endTime = Formats.readTime(endTime),
    done = done,
    doneAt = Formats.readMoment(doneAt),
    repeatMinutes = repeatMinutes,
    recurrence = Recurrence.parse(recurrence),
    canceled = canceled,
    body = body,
    editedAt = Formats.readMoment(editedAt),
    usualDate = Formats.readDate(usualDate),
    parentItemId = parentItemId,
    remindBeforeMinutes = remindBefore,
    filterId = filterId,
    dose = dose,
  )

fun ItemEntity.Companion.of(item: Item) =
  ItemEntity(
    id = item.id,
    kind = item.kind.name,
    title = item.title,
    dueDate = Formats.storeDate(item.dueDate),
    dueTime = Formats.storeTime(item.dueTime),
    endTime = Formats.storeTime(item.endTime),
    done = item.done,
    doneAt = Formats.storeMoment(item.doneAt),
    repeatMinutes = item.repeatMinutes,
    recurrence = item.recurrence?.format(),
    canceled = item.canceled,
    body = item.body,
    editedAt = Formats.storeMoment(item.editedAt),
    usualDate = Formats.storeDate(item.usualDate),
    parentItemId = item.parentItemId,
    remindBefore = item.remindBeforeMinutes,
    filterId = item.filterId,
    dose = item.dose,
  )

fun ReminderEntity.toReminder() = StoredReminder(id, itemId, Formats.readMoment(remindAt)!!, message, followUp, cameBack, Formats.readDate(dueOn))

fun ReminderEntity.Companion.of(itemId: Long, planned: PlannedReminder, followUp: Boolean = false) =
  ReminderEntity(itemId = itemId, remindAt = Formats.storeMoment(planned.at)!!, message = planned.message, followUp = followUp)

fun HistoryEntity.Companion.encode(reminders: List<StoredReminder>): String =
  reminders.joinToString("\n") { reminder ->
    Formats.storeMoment(reminder.at) + (reminder.message?.let { "\t" + it.replace(Regex("""\s+"""), " ") } ?: "")
  }

fun HistoryEntity.Companion.decode(text: String?): List<PlannedReminder> =
  text.orEmpty().lines().filter { it.isNotBlank() }.map { line ->
    val parts = line.split('\t', limit = 2)
    PlannedReminder(Formats.readMoment(parts[0])!!, parts.getOrNull(1))
  }
