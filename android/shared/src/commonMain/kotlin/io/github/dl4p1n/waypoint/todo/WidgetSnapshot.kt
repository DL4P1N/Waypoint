package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.look.Look
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the iPhone's Up next widget shows, written by the app as a small JSON file the widget reads (see docs/design/iphone.md,
 * Home Screen widget). The rows are To do's Up next as the Android widget lists them, open ones only (a row checked on the
 * widget comes back through [WidgetChecks]), at most [WidgetSnapshot.MAX_ROWS]. Titles and times only: no notes, steps or amounts.
 *
 * The widget's Swift side (android/iosApp/WaypointWidget/Snapshot.swift) reads the same names; change both together.
 */
@Serializable
data class WidgetSnapshot(
  /** Bumped when a name below changes meaning, so an older widget shows "Open Waypoint" rather than wrong rows. */
  val version: Int = VERSION,
  /** The day the rows were worked out on, "2026-12-16", so the widget can move Today to Overdue after midnight. */
  val today: String,
  val title: String = TodoWords.UP_NEXT,
  val colors: WidgetColors,
  val rows: List<WidgetSnapshotRow>,
  /** How many more open rows To do has past the ones here. */
  val more: Int = 0,
  /** Shown when there are no rows. */
  val empty: String = EMPTY,
) {
  fun toJson(): String = json.encodeToString(serializer(), this)

  companion object {
    const val VERSION = 1

    /** The most rows a widget needs: the medium one fits five short ones. */
    const val MAX_ROWS = 5

    const val EMPTY = "Nothing up next."

    /** The file in the app group's folder. */
    const val FILE_NAME = "up-next.json"

    private val json = Json { encodeDefaults = true }

    fun fromJson(text: String): WidgetSnapshot = Json { ignoreUnknownKeys = true }.decodeFromString(serializer(), text)

    /** The snapshot for [items] and the calendar [events] on To do on [today], in the picked [look]'s colours. */
    fun of(items: List<ItemEntity>, today: LocalDate, look: Look, events: List<CalendarTodoRow> = emptyList()): WidgetSnapshot {
      val byId = events.associateBy { it.id }
      val open = TodoRows.byDay(TodoRows.visible(items + events.map { it.toItem() }, today, hideDone = true), today).flatMap { group -> group.rows.map { group.label to it } }
      val rows =
        open.take(MAX_ROWS).map { (_, item) ->
          val now = later(item, today)
          val due = item.dueOn
          // A calendar event may cover several days, and only a deadline stays once the last one is over.
          val event = byId[item.id]
          val last = event?.lastDay ?: due
          val leaves = event != null && event.kind != ItemKind.Deadline
          WidgetSnapshotRow(
            title = item.title,
            day = now.day,
            time = item.dueAt?.let(TodoWords::time),
            due = due?.toString(),
            mark = now.mark,
            spoken = now.spoken,
            // Only the days still to come: a row that's overdue already stays as it is.
            tomorrow = due?.minus(1, DateTimeUnit.DAY)?.takeIf { it > today }?.let { later(item, it) },
            dueDay = due?.takeIf { it > today }?.let { later(item, it) },
            pastDue = last?.plus(1, DateTimeUnit.DAY)?.takeIf { it > today && !leaves }?.let { later(item, it) },
            lastDay = event?.lastDay?.takeIf { it != due }?.toString(),
            leaves = leaves,
            id = item.id,
          )
        }
      return WidgetSnapshot(today = today.toString(), colors = WidgetColors.of(look), rows = rows, more = open.size - rows.size)
    }

    /** How To do shows [item] on [day]: its day's label, its bar (TodoRows.mark) and what VoiceOver says. */
    fun later(item: ItemEntity, day: LocalDate): WidgetRowLater {
      val label = TodoRows.dayLabel(item.dueOn, day)
      val mark = TodoRows.mark(item, day)
      val time = item.dueAt?.let(TodoWords::time)
      // "Overdue" is said once, by the mark.
      val spoken = TodoRows.spokenName(item.title, null, listOfNotNull(label.takeIf { mark != TodoMark.Overdue }, time).joinToString(", "), mark)
      return WidgetRowLater(label, markName(mark), spoken)
    }

    /** "overdue", "today" (the red bar), "soon" (the exam bar), or null for no bar. */
    fun markName(mark: TodoMark): String? =
      when (mark) {
        TodoMark.Overdue -> MARK_OVERDUE
        TodoMark.Urgent -> MARK_TODAY
        TodoMark.Soon -> MARK_SOON
        else -> null
      }

    const val MARK_OVERDUE = "overdue"
    const val MARK_TODAY = "today"
    const val MARK_SOON = "soon"
  }
}

/** One row: its title, its day ("Today", "Overdue") and time ("3:00 PM"), and its bar. */
@Serializable
data class WidgetSnapshotRow(
  val title: String,
  val day: String,
  val time: String? = null,
  /** "2026-12-16", or null for no date. */
  val due: String? = null,
  val mark: String? = null,
  /** What VoiceOver says for the row. */
  val spoken: String,
  /**
   * How the row reads once the widget's day moves on without the app writing again: the day before it's due, its due
   * day, and the day after, worked out as To do would (no Overdue for a repeating item's today bar, and so on). Null
   * for a row with no date, or a day already past. An older snapshot has none, and the widget guesses as it did.
   */
  val tomorrow: WidgetRowLater? = null,
  val dueDay: WidgetRowLater? = null,
  val pastDue: WidgetRowLater? = null,
  /** A calendar event's last day when it covers several: it reads as today until then, and [pastDue] is after it. */
  val lastDay: String? = null,
  /** Set for a calendar event that leaves To do once its last day is over, rather than being overdue. */
  val leaves: Boolean = false,
  /** The row's id on To do, which the widget's check box hands back ([WidgetChecks]). */
  val id: Long? = null,
)

/** A row as it reads on a later day: "Tomorrow", "Today" or "Overdue", its bar, and what VoiceOver says. */
@Serializable
data class WidgetRowLater(
  val day: String,
  val mark: String? = null,
  val spoken: String,
)

/** The picked background's colours, as "#RRGGBB". */
@Serializable
data class WidgetColors(
  val background: String,
  val text: String,
  val secondaryText: String,
  val rule: String,
  val urgent: String,
  val soon: String,
  val dark: Boolean,
) {
  companion object {
    fun of(look: Look): WidgetColors {
      val page = look.background
      return WidgetColors(
        background = hex(page.background),
        text = hex(page.primaryText),
        secondaryText = hex(page.secondaryText),
        rule = hex(page.rule),
        urgent = hex(look.urgent),
        soon = hex(look.soon),
        dark = page.dark,
      )
    }

    /** 0xAARRGGBB to "#RRGGBB". */
    fun hex(argb: Long): String = "#" + (argb and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')
  }
}

/**
 * Rows checked off on the iPhone widget, waiting for the app. The widget can't open the database, so each check is an
 * empty file named by the row's id in the app group's [FOLDER] (android/iosApp/WaypointWidget/DoneChecks.swift;
 * checking again takes the file away). The app takes them in when it next opens or refreshes.
 */
object WidgetChecks {
  const val FOLDER = "widget-done"

  /** The rows to mark done for the files named [names]: the open ones among [rows]. Any other name is ignored. */
  fun toFinish(names: List<String>, rows: List<ItemEntity>): List<ItemEntity> {
    val ids = names.mapNotNull { it.toLongOrNull() }.toSet()
    return rows.filter { it.id in ids && !it.done && !it.canceled }
  }
}
