package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.PlannedReminder
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.StoredReminder

/**
 * The items table, with the PC's column names and text forms: due_date "yyyy-MM-dd", due_time "HH:mm",
 * recurrence "Unit/Interval/DayOfMonth", and moments as local "yyyy-MM-ddTHH:mm:ss".
 */
@Entity(tableName = "items", indices = [Index("parent_item_id"), Index(value = ["uid"], unique = true)])
data class ItemEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val kind: String,
  val title: String,
  @ColumnInfo(name = "due_date") val dueDate: String? = null,
  @ColumnInfo(name = "due_time") val dueTime: String? = null,
  @ColumnInfo(name = "end_time") val endTime: String? = null,
  val done: Boolean = false,
  @ColumnInfo(name = "done_at") val doneAt: String? = null,
  @ColumnInfo(name = "repeat_minutes") val repeatMinutes: Int? = null,
  val recurrence: String? = null,
  val canceled: Boolean = false,
  val body: String? = null,
  @ColumnInfo(name = "edited_at") val editedAt: String? = null,
  @ColumnInfo(name = "usual_date") val usualDate: String? = null,
  @ColumnInfo(name = "parent_item_id") val parentItemId: Long? = null,
  @ColumnInfo(name = "remind_before") val remindBefore: Int? = null,
  /** The user's own To do filter it's filed under (todo_filters.id), or null for Personal. */
  @ColumnInfo(name = "filter_id") val filterId: Long? = null,
  /** A repeating reminder marked as a dose, answered with Took it (see core/Doses). */
  @ColumnInfo(defaultValue = "0") val dose: Boolean = false,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toItem() =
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

  companion object {
    fun of(item: Item) =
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
  }
}

/**
 * A reminder. Message null means say the item's title. A follow-up is one Not now or 10 more minutes brought back.
 * CameBack is a card that was swiped away and comes back once, and DueOn is the date that card was for.
 */
@Entity(tableName = "reminders", indices = [Index("item_id"), Index("remind_at"), Index(value = ["uid"], unique = true)])
data class ReminderEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "item_id") val itemId: Long,
  @ColumnInfo(name = "remind_at") val remindAt: String,
  val message: String? = null,
  @ColumnInfo(name = "follow_up") val followUp: Boolean = false,
  @ColumnInfo(name = "came_back", defaultValue = "0") val cameBack: Boolean = false,
  @ColumnInfo(name = "due_on") val dueOn: String? = null,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toReminder() = StoredReminder(id, itemId, Formats.readMoment(remindAt)!!, message, followUp, cameBack, Formats.readDate(dueOn))

  companion object {
    fun of(itemId: Long, planned: PlannedReminder, followUp: Boolean = false) =
      ReminderEntity(itemId = itemId, remindAt = Formats.storeMoment(planned.at)!!, message = planned.message, followUp = followUp)
  }
}

/** What happened to an item and when. Kept for a History screen to come; Undo also reads it. */
object HistoryAction {
  const val DONE = "Done"
  const val PAST = "Past"
  const val CANCELED = "Canceled"
  const val REOPENED = "Reopened"
}

@Entity(tableName = "item_history", indices = [Index("item_id"), Index(value = ["uid"], unique = true)])
data class HistoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "happened_at") val happenedAt: String,
  val action: String,
  @ColumnInfo(name = "item_id") val itemId: Long,
  val kind: String,
  val title: String,
  @ColumnInfo(name = "due_date") val dueDate: String? = null,
  @ColumnInfo(name = "next_due_date") val nextDueDate: String? = null,
  /** The reminders a repeating item had before it moved on, so Undo can put them back. One per line. */
  val reminders: String? = null,
  @ColumnInfo(name = "undoes_id") val undoesId: Long? = null,
  val hidden: Boolean = false,
  @ColumnInfo(name = "usual_date") val usualDate: String? = null,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  companion object {
    fun encode(reminders: List<StoredReminder>): String =
      reminders.joinToString("\n") { reminder ->
        Formats.storeMoment(reminder.at) + (reminder.message?.let { "\t" + it.replace(Regex("""\s+"""), " ") } ?: "")
      }

    fun decode(text: String?): List<PlannedReminder> =
      text.orEmpty().lines().filter { it.isNotBlank() }.map { line ->
        val parts = line.split('\t', limit = 2)
        PlannedReminder(Formats.readMoment(parts[0])!!, parts.getOrNull(1))
      }
  }
}
