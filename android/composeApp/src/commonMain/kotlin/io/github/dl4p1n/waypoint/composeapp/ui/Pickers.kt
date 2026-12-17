package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/*
 * Picking a day, a time and weekdays, drawn in Foundation (the Android app uses Material's pickers for the last two).
 * The day picker is the PC's Pick a date window, as the Android app's PickDayDialog: the usual days one tap away, a
 * month to tap a day in, and an optional time typed in. Each dialog is a [CenterDialog]: put it last in the screen's
 * root Box, with a request while it's open and null when it isn't.
 */

/** The words and the date sums behind the pickers: the Android app's core/PickDate, without java.time. */
object DayPicking {
  const val TITLE = "Pick a date"
  const val MOVE = "Move"
  const val CHOOSE = "Choose"
  const val TIME_TITLE = "Pick a time"
  const val TIME_HINT = "Time, optional (5:30 PM)"
  const val TIME_PROBLEM = "Try a time like 5:30 PM."
  const val PREVIOUS_MONTH = "Previous month"
  const val NEXT_MONTH = "Next month"
  val DAY_NAMES = listOf("Su", "Mo", "Tu", "We", "Th", "Fr", "Sa")

  private val months = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

  /** "3 items", the picker's heading when several rows move together. */
  fun severalTitle(count: Int) = "$count items"

  /** Today, tomorrow, the coming Saturday (today, on a weekend), and next Monday. */
  fun quickDates(today: LocalDate): List<Pair<String, LocalDate>> {
    val weekend = if (today.dayOfWeek == DayOfWeek.SATURDAY || today.dayOfWeek == DayOfWeek.SUNDAY) today else next(today, DayOfWeek.SATURDAY)
    return listOf("Today" to today, "Tomorrow" to today.plus(1, DateTimeUnit.DAY), "This weekend" to weekend, "Next week" to next(today, DayOfWeek.MONDAY))
  }

  /** The first [day] after [from], never [from] itself. */
  fun next(from: LocalDate, day: DayOfWeek): LocalDate {
    val ahead = ((day.isoDayNumber - from.dayOfWeek.isoDayNumber) % 7 + 7) % 7
    return from.plus(if (ahead == 0) 7 else ahead, DateTimeUnit.DAY)
  }

  /** The first of [date]'s month, which stands for the month. */
  fun monthOf(date: LocalDate): LocalDate = LocalDate(date.year, date.month, 1)

  /** Six weeks of days, Sunday first, covering [month]'s month. */
  fun monthGrid(month: LocalDate): List<LocalDate> {
    val first = monthOf(month)
    val start = first.minus(first.dayOfWeek.isoDayNumber % 7, DateTimeUnit.DAY)
    return (0 until 42).map { start.plus(it, DateTimeUnit.DAY) }
  }

  /** "December 2026". */
  fun monthLabel(month: LocalDate): String = "${months[month.month.ordinal]} ${month.year}"

  /** What VoiceOver says for a day: "December 8". */
  fun dayName(date: LocalDate): String = "${months[date.month.ordinal]} ${date.day}"

  /** "5:30 PM", or blank for no time. */
  fun showTime(time: LocalTime?): String = time?.let(TodoWords::time) ?: ""

  /**
   * Reads a time box: "5:30 PM", "5:30pm", "5 PM", "5pm" or "17:30". Blank is no time and [TimeReading.ok]; text that
   * can't be read is no time and not ok.
   */
  fun readTime(text: String): TimeReading {
    val clean = text.trim().uppercase()
    if (clean.isEmpty()) return TimeReading(null, ok = true)
    twelveHour.matchEntire(clean)?.let { match ->
      val hour = match.groupValues[1].toInt()
      val minute = match.groupValues[2].ifEmpty { "0" }.toInt()
      if (hour in 1..12 && minute in 0..59) {
        val pm = match.groupValues[3] == "PM"
        return TimeReading(LocalTime(hour % 12 + if (pm) 12 else 0, minute), ok = true)
      }
    }
    twentyFourHour.matchEntire(clean)?.let { match ->
      val hour = match.groupValues[1].toInt()
      val minute = match.groupValues[2].toInt()
      if (hour in 0..23 && minute in 0..59) return TimeReading(LocalTime(hour, minute), ok = true)
    }
    return TimeReading(null, ok = false)
  }

  private val twelveHour = Regex("(\\d{1,2})(?::(\\d{2}))? ?(AM|PM)")
  private val twentyFourHour = Regex("(\\d{1,2}):(\\d{2})")

  data class TimeReading(val time: LocalTime?, val ok: Boolean)
}

/**
 * What [PickDayDialog] asks: the item's [title] (or [DayPicking.severalTitle]), the day it starts on, and its time.
 * [asksForTime] is false for a repeating item, which keeps its usual time, and for several rows at once, which each
 * keep their own. [confirm] is "Move" when it moves something, "Choose" otherwise.
 */
data class PickDayRequest(
  val title: String,
  val initial: LocalDate,
  val initialTime: LocalTime? = null,
  val asksForTime: Boolean = true,
  val confirm: String = DayPicking.MOVE,
)

/**
 * The PC's Pick a date window while [request] isn't null: the title, Today / Tomorrow / This weekend / Next week,
 * a month to tap a day in (‹ › change month), an optional time, and Cancel and [PickDayRequest.confirm]. A time that
 * can't be read stays open with a problem under it. Picking calls [onPicked] and then [onDismiss].
 */
@Composable
fun BoxScope.PickDayDialog(request: PickDayRequest?, today: LocalDate, onPicked: (LocalDate, LocalTime?) -> Unit, onDismiss: () -> Unit) {
  CenterDialog(request, onDismiss) { asked ->
    PickDayContent(asked, today, onPicked, onDismiss)
  }
}

@Composable
private fun PickDayContent(asked: PickDayRequest, today: LocalDate, onPicked: (LocalDate, LocalTime?) -> Unit, onDismiss: () -> Unit) {
  val colors = WaypointTheme.colors
  var date by remember(asked) { mutableStateOf(asked.initial) }
  var month by remember(asked) { mutableStateOf(DayPicking.monthOf(asked.initial)) }
  var time by remember(asked) { mutableStateOf(DayPicking.showTime(asked.initialTime)) }
  var problem by remember(asked) { mutableStateOf(false) }
  fun pick(day: LocalDate) {
    date = day
    month = DayPicking.monthOf(day)
  }
  val go = {
    val reading = DayPicking.readTime(if (asked.asksForTime) time else "")
    if (reading.ok) {
      onPicked(date, reading.time)
      onDismiss()
    } else {
      problem = true
    }
  }

  Column {
    Words(asked.title, WaypointTheme.type.bodyMedium, Modifier.padding(bottom = 12.dp).semantics { heading() }, color = colors.secondaryText)
    FlowRow(Modifier.selectableGroup().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      DayPicking.quickDates(today).forEach { (label, day) -> ChoiceChip(label, day == date, { pick(day) }) }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      LinkButton("‹", { month = month.minus(1, DateTimeUnit.MONTH) }, description = DayPicking.PREVIOUS_MONTH)
      Changing(month, Modifier.weight(1f)) { shown ->
        Words(
          DayPicking.monthLabel(shown),
          WaypointTheme.type.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
          Modifier.fillMaxWidth().semantics { heading() },
          align = TextAlign.Center,
        )
      }
      LinkButton("›", { month = month.plus(1, DateTimeUnit.MONTH) }, description = DayPicking.NEXT_MONTH)
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).clearAndSetSemantics {}) {
      DayPicking.DAY_NAMES.forEach { name -> Words(name, WaypointTheme.type.labelMedium, Modifier.weight(1f), color = colors.secondaryText, align = TextAlign.Center) }
    }
    // Another month crossfades in.
    Changing(month) { shownMonth ->
    Column(Modifier.selectableGroup()) {
      DayPicking.monthGrid(shownMonth).chunked(7).forEach { week ->
        Row(Modifier.fillMaxWidth()) {
          week.forEach { day ->
            val picked = day == date
            Box(
              Modifier.weight(1f)
                .height(44.dp)
                .focusOutline()
                .selectable(picked, role = Role.RadioButton) { pick(day) }
                .background(calmColor(if (picked) colors.accent else colors.accent.copy(alpha = 0f)))
                .then(if (day == today && !picked) Modifier.border(1.dp, colors.rule) else Modifier)
                .semantics { contentDescription = DayPicking.dayName(day) + if (day == today) ", today" else "" },
              contentAlignment = Alignment.Center,
            ) {
              Words(
                day.day.toString(),
                WaypointTheme.type.bodyMedium.copy(fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal),
                Modifier.clearAndSetSemantics {},
                color =
                  calmColor(
                    when {
                      picked -> colors.onAccent
                      day.month != shownMonth.month -> colors.finished
                      else -> colors.text
                    }
                  ),
              )
            }
          }
        }
      }
    }
    }
    if (asked.asksForTime) {
      Field(
        value = time,
        onValueChange = {
          time = it
          problem = false
        },
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        hint = DayPicking.TIME_HINT,
        problem = if (problem) DayPicking.TIME_PROBLEM else null,
        capitalization = KeyboardCapitalization.None,
        imeAction = ImeAction.Done,
        onAction = { go() },
      )
    }
    DialogButtons(asked.confirm, { go() }, onDismiss, Modifier.padding(top = 14.dp))
  }
}

/** What [PickTimeDialog] asks: its [title], the time it starts on (9:00 AM when there's none), and the minute steps. */
data class PickTimeRequest(
  val title: String = DayPicking.TIME_TITLE,
  val initial: LocalTime? = null,
  val minuteStep: Int = 5,
  val confirm: String = DayPicking.CHOOSE,
)

/**
 * A time, picked by taps rather than a wheel: the time as it stands in big figures, a grid of hours (1 to 12), a
 * grid of minutes every [PickTimeRequest.minuteStep], and AM | PM. A starting minute off the steps keeps its own
 * square. Choosing calls [onPicked] and then [onDismiss].
 */
@Composable
fun BoxScope.PickTimeDialog(request: PickTimeRequest?, onPicked: (LocalTime) -> Unit, onDismiss: () -> Unit) {
  CenterDialog(request, onDismiss, heading = { it.title }) { asked ->
    val start = asked.initial ?: LocalTime(9, 0)
    var hour by remember(asked) { mutableStateOf(if (start.hour % 12 == 0) 12 else start.hour % 12) }
    var minute by remember(asked) { mutableStateOf(start.minute) }
    var pm by remember(asked) { mutableStateOf(start.hour >= 12) }
    val chosen = LocalTime(hour % 12 + if (pm) 12 else 0, minute)
    val step = asked.minuteStep.coerceIn(1, 30)
    val minutes = ((0 until 60 step step).toList() + start.minute).distinct().sorted()

    Words(TodoWords.time(chosen), WaypointTheme.type.figure, Modifier.semantics { contentDescription = "Picked ${TodoWords.time(chosen)}" })
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      PickerLabel("Hour")
      CellGrid((1..12).toList(), hour, { hour = it }, label = { it.toString() }, description = { "$it o'clock" })
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      PickerLabel("Minute")
      CellGrid(minutes, minute, { minute = it }, label = { it.toString().padStart(2, '0') }, description = { "$it minutes" })
    }
    Segmented(listOf(false, true), pm, { pm = it }, label = { if (it) "PM" else "AM" }, modifier = Modifier.fillMaxWidth())
    DialogButtons(
      asked.confirm,
      {
        onPicked(chosen)
        onDismiss()
      },
      onDismiss,
    )
  }
}

/**
 * The days of the week as seven squares, any number picked (bedtime's nights, a repeat's days): picked ones are
 * filled with the accent. [firstDay] is Sunday, as on the PC.
 */
@Composable
fun WeekdayPicker(selected: Set<DayOfWeek>, onChange: (Set<DayOfWeek>) -> Unit, modifier: Modifier = Modifier, firstDay: DayOfWeek = DayOfWeek.SUNDAY) {
  val colors = WaypointTheme.colors
  val days = (0 until 7).map { DayOfWeek.entries[(firstDay.ordinal + it) % 7] }
  Row(modifier.fillMaxWidth().border(1.dp, colors.rule)) {
    days.forEachIndexed { index, day ->
      val picked = day in selected
      if (index > 0) Box(Modifier.width(1.dp).height(44.dp).background(colors.rule))
      Box(
        Modifier.weight(1f)
          .heightIn(min = 44.dp)
          .focusOutline()
          .toggleable(picked, role = Role.Checkbox) { on -> onChange(if (on) selected + day else selected - day) }
          .background(calmColor(if (picked) colors.accent else colors.accent.copy(alpha = 0f)))
          .semantics { contentDescription = day.name.lowercase().replaceFirstChar { it.uppercase() } },
        contentAlignment = Alignment.Center,
      ) {
        Words(
          day.name.take(2).lowercase().replaceFirstChar { it.uppercase() },
          WaypointTheme.type.labelLarge.copy(fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal),
          Modifier.clearAndSetSemantics {},
          color = calmColor(if (picked) colors.onAccent else colors.text),
        )
      }
    }
  }
}

/** A small label over a picker's part ("Hour"). */
@Composable
private fun PickerLabel(text: String) {
  Words(text, WaypointTheme.type.labelMedium, Modifier.semantics { heading() }, color = WaypointTheme.colors.secondaryText)
}

/** [options] in rows of six equal squares, 44 dp high; the picked one filled with the accent. */
@Composable
private fun <T> CellGrid(options: List<T>, selected: T, onSelect: (T) -> Unit, label: (T) -> String, description: (T) -> String) {
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    options.chunked(6).forEach { row ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        row.forEach { option ->
          val picked = option == selected
          Box(
            Modifier.weight(1f)
              .height(44.dp)
              .focusOutline()
              .selectable(picked, role = Role.RadioButton) { onSelect(option) }
              .background(calmColor(if (picked) colors.accent else colors.accent.copy(alpha = 0f)))
              .border(1.dp, calmColor(if (picked) colors.accent else colors.rule))
              .semantics { contentDescription = description(option) },
            contentAlignment = Alignment.Center,
          ) {
            Words(
              label(option),
              WaypointTheme.type.bodyMedium.copy(fontSize = 15.sp, fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal),
              Modifier.clearAndSetSemantics {},
              color = calmColor(if (picked) colors.onAccent else colors.text),
              maxLines = 1,
            )
          }
        }
        repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
}
