package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.look.Look
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the iPhone's Up next widget shows, written by the app as a small JSON file the widget reads (see docs/design/iphone.md,
 * Home Screen widget). The rows are To do's Up next as the Android widget lists them, open ones only (the iPhone widget
 * has no boxes to tick), at most [WidgetSnapshot.MAX_ROWS]. Titles and times only: no notes, steps or amounts.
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

    /** The snapshot for [items] on [today], in the picked [look]'s colours. */
    fun of(items: List<ItemEntity>, today: LocalDate, look: Look): WidgetSnapshot {
      val open = TodoRows.byDay(TodoRows.visible(items, today, hideDone = true), today).flatMap { group -> group.rows.map { group.label to it } }
      val rows =
        open.take(MAX_ROWS).map { (day, item) ->
          val mark = TodoRows.mark(item, today)
          val time = item.dueAt?.let(TodoWords::time)
          WidgetSnapshotRow(
            title = item.title,
            day = day,
            time = time,
            due = item.dueOn?.toString(),
            mark = markName(mark),
            // "Overdue" is said once, by the mark.
            spoken = TodoRows.spokenName(item.title, null, listOfNotNull(day.takeIf { mark != TodoMark.Overdue }, time).joinToString(", "), mark),
          )
        }
      return WidgetSnapshot(today = today.toString(), colors = WidgetColors.of(look), rows = rows, more = open.size - rows.size)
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
