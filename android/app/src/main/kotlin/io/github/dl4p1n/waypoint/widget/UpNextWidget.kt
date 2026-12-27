package io.github.dl4p1n.waypoint.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity as startActivityIntent
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.calendar.CalendarTodo as SharedTodo
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.core.ItemMark
import io.github.dl4p1n.waypoint.core.ItemMarks
import io.github.dl4p1n.waypoint.core.WidgetLine
import io.github.dl4p1n.waypoint.core.WidgetRows
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.theme.WaypointColors
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update

/**
 * To do's Up next on the home screen, built with Jetpack Glance in the app's look: its background and accent. Its rows
 * are To do's: typed items and the calendars' events it lists. Each box finishes its item or event (or puts it back)
 * the same way the box on To do does, so the change shows in the app and syncs like any other. Tapping anywhere else
 * opens To do, and + opens its capture box.
 */
class UpNextWidget : GlanceAppWidget() {
  override val sizeMode: SizeMode = SizeMode.Exact

  /**
   * The rows are read inside the content, not once before it: while the widget's session lives, an update only
   * recomposes, so rows read once would keep showing a box as it was before a tap, and a second tap would undo it.
   */
  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val app = WaypointApp.of(context)
    val rows = rows(app.repository, hideDone = { app.settings.hideDone }, redraws, app.schedule::observeOccurrences)
    val first = rows.first()
    provideContent {
      val lines by rows.collectAsState(first)
      val accent by app.look.accent.collectAsState()
      val background by app.look.background.collectAsState()
      UpNext(lines, accent.colors(background))
    }
  }

  companion object {
    /** Bumped on each redraw, so a widget showing reads the day and Hide done again, not only a change to the items. */
    private val redraws = MutableStateFlow(0L)

    /**
     * The widget's rows, read again each time the items or the calendars' events change or [redraws] says to.
     * [occurrences] gives the calendars' shown events between two days (ScheduleRepository.observeOccurrences); with
     * none, the rows are the typed items alone. They're read a day wider than To do reads them, so a widget still
     * showing at midnight has the new day's, and each redraw picks the rows for the day it is then.
     */
    fun rows(
      repository: TodoRepository,
      hideDone: () -> Boolean,
      redraws: Flow<Any> = flowOf(Unit),
      occurrences: ((LocalDate, LocalDate) -> Flow<List<StoredOccurrence>>)? = null,
      zone: () -> ZoneId = ZoneId::systemDefault,
    ): Flow<List<WidgetLine>> {
      val day = repository.now().toLocalDate()
      val events = occurrences?.invoke(day.minusDays(SharedTodo.OVERDUE_DAYS + 1L), day.plusDays(SharedTodo.EXAM_DAYS + 2L)) ?: flowOf(emptyList())
      return combine(repository.observeList(), events, redraws) { items, stored, _ ->
          val today = repository.now().toLocalDate()
          WidgetRows.lines(items, today, hideDone(), CalendarTodo.rows(stored, today, zone()))
        }
        .distinctUntilChanged()
    }

    /** Redraws every Up next widget, after a change to the items from anywhere: the app, a reminder, or a sync. */
    suspend fun refresh(context: Context) {
      redraws.update { it + 1 }
      if (GlanceAppWidgetManager(context).getGlanceIds(UpNextWidget::class.java).isNotEmpty()) UpNextWidget().updateAll(context)
    }
  }
}

class UpNextWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = UpNextWidget()
}

/** A widget box: finishes its item or calendar event, or puts a done one back, as To do's box does. */
class ToggleDone : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val id = parameters[ITEM] ?: return
    val app = WaypointApp.of(context)
    if (SharedTodo.isCalendarRow(id)) {
      toggleEvent(app.schedule, SharedTodo.occurrenceId(id)) { app.database.calendars().occurrence(it)?.done }
    } else {
      toggle(app.repository, id, app.doses)
    }
    UpNextWidget().update(context, glanceId)
  }

  companion object {
    /** The row's id: a typed item's, or a calendar event's occurrence made negative (calendar.CalendarTodo). */
    val ITEM = ActionParameters.Key<Long>("item_id")

    /**
     * The box on a calendar event's row: done, or open again, on the calendar's own event, as To do's box does it.
     * [isDone] reads how the event is now, so a tap follows what's stored and not what was drawn. False when it's gone.
     */
    suspend fun toggleEvent(schedule: ScheduleRepository, occurrenceId: Long, isDone: suspend (Long) -> Boolean?): Boolean {
      val done = isDone(occurrenceId) ?: return false
      schedule.setDone(occurrenceId, !done)
      return true
    }

    /**
     * The box's change, through To do's own finish and reopen, so History, reminders, a repeat's next date and sync
     * all follow as they do in the app. A dose's box is its Took it, so it's kept as taken. False when the item is gone.
     */
    suspend fun toggle(repository: TodoRepository, id: Long, doses: DoseRepository? = null): Boolean {
      val item = repository.find(id) ?: return false
      if (item.done) return repository.reopen(id)
      if (doses != null && Doses.isDose(item) && doses.take(id) != null) return true
      return repository.finish(id) != null
    }
  }
}

private fun ColorProvider(color: Color) = androidx.glance.unit.ColorProvider(color)

@Composable
private fun UpNext(lines: List<WidgetLine>, colors: WaypointColors) {
  val open = actionStartActivity<MainActivity>()
  val add = startActivityIntent(CaptureActivity.intent(LocalContext.current))
  Column(GlanceModifier.fillMaxSize().background(colors.background).padding(top = 4.dp)) {
    Row(GlanceModifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(
        WidgetRows.TITLE,
        style = TextStyle(color = ColorProvider(colors.text), fontSize = 20.sp, fontWeight = FontWeight.Normal),
        modifier = GlanceModifier.defaultWeight().clickable(open).padding(vertical = 8.dp).semantics { contentDescription = WidgetRows.OPEN },
      )
      Box(
        GlanceModifier.size(44.dp).clickable(add).semantics { contentDescription = WidgetRows.ADD },
        contentAlignment = Alignment.Center,
      ) {
        Image(ImageProvider(R.drawable.ic_add), contentDescription = null, colorFilter = ColorFilter.tint(ColorProvider(colors.text)), modifier = GlanceModifier.size(22.dp))
      }
    }
    Spacer(GlanceModifier.fillMaxWidth().height(1.dp).background(colors.rule))
    if (lines.isEmpty()) {
      Box(GlanceModifier.fillMaxSize().clickable(open).padding(16.dp), contentAlignment = Alignment.Center) {
        Text(WidgetRows.EMPTY, style = TextStyle(color = ColorProvider(colors.secondaryText), fontSize = 14.sp))
      }
    } else {
      LazyColumn(GlanceModifier.fillMaxSize()) {
        items(lines, itemId = { line -> if (line is WidgetLine.Row) line.item.id else -line.hashCode().toLong() - 1 }) { line ->
          when (line) {
            is WidgetLine.Heading -> Heading(line.label, colors)
            is WidgetLine.Row -> ItemRow(line, colors)
          }
        }
      }
    }
  }
}

@Composable
private fun Heading(label: String, colors: WaypointColors) {
  Text(
    label,
    style = TextStyle(color = ColorProvider(colors.secondaryText), fontSize = 13.sp),
    modifier = GlanceModifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 2.dp),
  )
}

@Composable
private fun ItemRow(line: WidgetLine.Row, colors: WaypointColors) {
  val item = line.item
  val done = item.done
  Row(GlanceModifier.fillMaxWidth().padding(start = 8.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Spacer(GlanceModifier.width(3.dp).height(24.dp).background(markColor(line.mark, colors)))
    Box(
      GlanceModifier.size(44.dp)
        .clickable(actionRunCallback<ToggleDone>(actionParametersOf(ToggleDone.ITEM to item.id)))
        .semantics { contentDescription = WidgetRows.boxLabel(item) },
      contentAlignment = Alignment.Center,
    ) {
      Image(
        ImageProvider(if (done) R.drawable.widget_box_done else R.drawable.widget_box_open),
        contentDescription = null,
        colorFilter = ColorFilter.tint(ColorProvider(if (done) colors.finished else colors.boxFrame)),
        modifier = GlanceModifier.size(18.dp),
      )
    }
    Column(
      GlanceModifier.defaultWeight().clickable(actionStartActivity<MainActivity>()).padding(vertical = 6.dp).semantics { contentDescription = line.spoken },
    ) {
      Text(
        item.title,
        maxLines = 2,
        style =
          TextStyle(
            color = ColorProvider(if (done) colors.finished else colors.text),
            fontSize = 15.sp,
            textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
          ),
      )
      if (line.detail.isNotEmpty()) {
        Text(line.detail, maxLines = 1, style = TextStyle(color = ColorProvider(if (done) colors.finished else colors.secondaryText), fontSize = 13.sp))
      }
    }
  }
}

/**
 * The bar's colour, as on To do: red for due today or past its date, white for an exam soon, and none for the rest
 * or once it's done.
 */
private fun markColor(mark: ItemMark?, colors: WaypointColors): Color =
  when {
    mark == null || !ItemMarks.standsOut(mark) -> Color.Transparent
    mark == ItemMark.Soon -> colors.soon
    else -> colors.urgent
  }
