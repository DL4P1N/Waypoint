package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.dl4p1n.waypoint.core.PickDate
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

object PickDayTags {
  const val DIALOG = "pick-day"
  const val TIME = "pick-day-time"
  const val GO = "pick-day-go"

  fun day(date: LocalDate) = "pick-day-$date"
}

/**
 * The PC's Pick a date window: the item's title, the usual days one tap away (Today, Tomorrow, This weekend, Next
 * week), a month to tap a day in, and an optional time. [asksForTime] is false for a repeating item, which keeps its
 * usual time, and for several rows at once, which each keep their own. [confirm] is "Move" when it moves something.
 */
@Composable
fun PickDayDialog(
  title: String,
  initial: LocalDate,
  today: LocalDate,
  onPicked: (LocalDate, LocalTime?) -> Unit,
  onDismiss: () -> Unit,
  initialTime: LocalTime? = null,
  asksForTime: Boolean = true,
  confirm: String = PickDate.MOVE,
) {
  val colors = WaypointTheme.colors
  var date by remember { mutableStateOf(initial) }
  var month by remember { mutableStateOf(YearMonth.from(initial)) }
  var time by remember { mutableStateOf(PickDate.showTime(initialTime)) }
  var problem by remember { mutableStateOf(false) }
  fun pick(day: LocalDate) {
    date = day
    month = YearMonth.from(day)
  }
  val go = {
    val reading = PickDate.readTime(if (asksForTime) time else "")
    if (reading.ok) {
      onPicked(date, reading.time)
      onDismiss()
    } else {
      problem = true
    }
  }

  Dialog(onDismissRequest = onDismiss) {
    Surface(color = colors.background, contentColor = colors.text, shape = RectangleShape, modifier = Modifier.dialogIn().border(1.dp, colors.rule).testTag(PickDayTags.DIALOG)) {
      // It scrolls when the window is short (the phone on its side, a split screen), so Choose can always be reached.
      Column(Modifier.widthIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(18.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(bottom = 12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 12.dp)) {
          PickDate.quickDates(today).forEach { (label, day) -> SecondaryButton(label, onClick = { pick(day) }, quiet = true) }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
          MonthArrow("‹", PickDate.PREVIOUS_MONTH) { month = month.minusMonths(1) }
          Text(PickDate.monthLabel(month), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
          MonthArrow("›", PickDate.NEXT_MONTH) { month = month.plusMonths(1) }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
          PickDate.DAY_NAMES.forEach { name ->
            Text(name, style = MaterialTheme.typography.labelMedium, color = colors.secondaryText, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
          }
        }
        PickDate.monthGrid(month).chunked(7).forEach { week ->
          Row(Modifier.fillMaxWidth()) {
            week.forEach { day ->
              val picked = day == date
              Box(
                Modifier.weight(1f)
                  .height(40.dp)
                  .background(if (picked) colors.accent else colors.background)
                  .clickable(role = Role.Button) { pick(day) }
                  .semantics {
                    contentDescription = PickDate.dayName(day)
                    selected = picked
                  }
                  .testTag(PickDayTags.day(day)),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  day.dayOfMonth.toString(),
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal,
                  color =
                    when {
                      picked -> colors.onAccent
                      day.month != month.month -> colors.finished
                      else -> colors.text
                    },
                )
              }
            }
          }
        }
        if (asksForTime) {
          WaypointField(
            value = time,
            onValueChange = {
              time = it
              problem = false
            },
            placeholder = PickDate.TIME_HINT,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { go() }),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag(PickDayTags.TIME),
          )
          Appear(problem) {
            Text(
              PickDate.TIME_PROBLEM,
              style = MaterialTheme.typography.bodyMedium,
              color = colors.secondaryText,
              modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
          }
        }
        ButtonPair(confirm = confirm, onConfirm = go, onDismiss = onDismiss, modifier = Modifier.fillMaxWidth().padding(top = 14.dp).testTag(PickDayTags.GO))
      }
    }
  }
}

@Composable
private fun MonthArrow(glyph: String, description: String, onClick: () -> Unit) {
  IconButton(
    onClick = onClick,
    colors = IconButtonDefaults.iconButtonColors(contentColor = WaypointTheme.colors.secondaryText),
    modifier = Modifier.semantics { contentDescription = description },
  ) {
    Text(glyph, style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
  }
}
