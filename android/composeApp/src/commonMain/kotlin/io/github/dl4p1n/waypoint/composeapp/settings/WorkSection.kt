package io.github.dl4p1n.waypoint.composeapp.settings

import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.MoneyField
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Panel
import io.github.dl4p1n.waypoint.composeapp.ui.PanelLine
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.WeekdayPicker
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.savingClick
import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.budget.TypedMoney
import io.github.dl4p1n.waypoint.evening.EveningReply
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.evening.WorkShift
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

/** A removed row, kept for Undo, with the part of the section its reply goes under. */
private class Removed(val text: String, val undo: suspend () -> EveningReply, val show: (String) -> Unit)

/**
 * Settings, Work hours, as on Android and the PC: the regular week and one-off shifts and days off, each with × to
 * take it off (and Undo), I work from home (no commute box, so nothing says to leave for work), and the hourly pay
 * for estimating paychecks. It's the shared [EveningStore], on the synced database, so the PC and Android see the same
 * hours. [after] runs after each change, so bedtime's notifications follow. [today] is the page's date, and
 * [shiftDate] the day a shift or day off goes on, picked by [onPickDate].
 */
@Composable
internal fun WorkSection(evening: EveningStore, after: suspend () -> Unit, today: LocalDate, shiftDate: LocalDate, onPickDate: () -> Unit) {
  val scope = rememberCoroutineScope()
  val weekly by remember(evening) { evening.observeWeekly() }.collectAsState(emptyList())
  val dates by remember(evening, today) { evening.observeDates(today) }.collectAsState(emptyList())
  val commute by remember(evening) { evening.observePreference(Work.COMMUTE_KEY) }.collectAsState(null)
  val rate by remember(evening) { evening.observePreference(Work.HOURLY_RATE_KEY) }.collectAsState(null)
  val numbers by remember(evening) { evening.observeMoneyNumbers() }.collectAsState(MoneyNumbers.USUAL)
  val remote = (Work.readCommute(commute) ?: WorkShift.DEFAULT_COMMUTE_MINUTES) == 0
  // Empty until a rate is set; the box's hint shows an example.
  val rateCents = Work.readRate(rate)

  var picked by remember { mutableStateOf(emptySet<DayOfWeek>()) }
  var weeklyStart by remember { mutableStateOf("") }
  var weeklyEnd by remember { mutableStateOf("") }
  var weeklyStatus by remember { mutableStateOf<String?>(null) }
  var shiftStart by remember { mutableStateOf("") }
  var shiftEnd by remember { mutableStateOf("") }
  var shiftStatus by remember { mutableStateOf<String?>(null) }
  var rateText by remember(rateCents) { mutableStateOf(Work.rateText(rateCents)) }
  var rateHint by remember { mutableStateOf<String?>(null) }
  var workStatus by remember { mutableStateOf<String?>(null) }
  var removed by remember { mutableStateOf<Removed?>(null) }

  fun run(change: suspend () -> EveningReply, show: (String) -> Unit, then: (EveningReply) -> Unit = {}) {
    removed = null
    scope.launch {
      val reply = change()
      show(reply.text)
      then(reply)
      after()
    }
  }

  // Removed straight away, with an Undo that sets the same hours again, as on the PC. The message goes in the Undo
  // bar rather than under the list, so there's one place that says it.
  fun remove(change: suspend () -> EveningReply, undo: suspend () -> EveningReply, show: (String) -> Unit) {
    scope.launch {
      val reply = change()
      if (reply.isAnswer) {
        removed = null
        show(reply.text)
      } else {
        show("")
        removed = Removed(reply.text, undo, show)
      }
      after()
    }
  }

  GroupHeading("Work hours")
  Appearing(removed) { bar -> UndoBar(bar.text, "Undo", onAction = { run(bar.undo, bar.show) }, onClose = { removed = null }) }
  // A row added opens in place and one removed folds away; the last one going crossfades to the note.
  Changing(weekly.isEmpty()) { empty ->
    if (empty) {
      Note(Work.NO_WEEKLY, Modifier.padding(start = PageMargins.Start, end = PageMargins.End))
    } else {
      Panel(
        rows =
          weekly.map { hours ->
            @Composable {
              WorkRow(Work.weeklyRow(hours), Work.weeklyRemoveLabel(hours)) {
                remove({ evening.removeWeekly(hours.day) }, { evening.putWeeklyBack(hours) }) { weeklyStatus = it }
              }
            }
          },
        keys = weekly.map { it.day },
      )
    }
  }

  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End)) {
    FieldLabel("Regular hours: pick the days, then the times")
    WeekdayPicker(picked, { picked = it }, firstDay = DayOfWeek.MONDAY)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Field(weeklyStart, { weeklyStart = it }, Modifier.weight(1f), hint = "Starts, or 9-5", description = "Regular hours start")
      Field(weeklyEnd, { weeklyEnd = it }, Modifier.weight(1f), hint = "Ends", description = "Regular hours end")
      OutlinedButton(
        "Save",
        onClick = savingClick {
          val days = Work.WEEK.filter { it in picked }
          val hours = Work.readHours(weeklyStart, weeklyEnd)
          when {
            days.isEmpty() -> weeklyStatus = Work.PICK_A_DAY
            hours == null -> weeklyStatus = Work.TIMES_HINT
            else ->
              run({ evening.setWeekly(days, hours.first, hours.second) }, { weeklyStatus = it }) { reply ->
                // The days stay picked, so the same days can be given other hours straight after.
                if (!reply.isAnswer) {
                  weeklyStart = ""
                  weeklyEnd = ""
                }
              }
          }
        },
        description = "Save regular hours",
      )
    }
    Appearing(weeklyStatus?.takeIf { it.isNotEmpty() }) { StatusNote(it) }

    FieldLabel("One-off shifts and days off")
  }
  Changing(dates.isEmpty()) { empty ->
    if (empty) {
      Note(Work.NO_DATES, Modifier.padding(start = PageMargins.Start, end = PageMargins.End))
    } else {
      val days = dates.groupBy { it.date }
      Panel(
        rows =
          days.flatMap { (date, sameDay) ->
            sameDay.map { entry ->
              @Composable {
                WorkRow(Work.dateRow(entry), Work.dateRemoveLabel(date)) {
                  remove({ evening.removeDate(date) }, { evening.putDatesBack(sameDay) }) { shiftStatus = it }
                }
              }
            }
          },
        keys = days.values.flatten(),
      )
    }
  }
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End)) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      OutlinedButton(Work.shiftDateButton(shiftDate), onPickDate, description = "Day: ${Work.shiftDateButton(shiftDate)}. Pick another")
      Field(shiftStart, { shiftStart = it }, Modifier.weight(1f), hint = "Starts, or 9-5", description = "Shift starts")
      Field(shiftEnd, { shiftEnd = it }, Modifier.weight(1f), hint = "Ends", description = "Shift ends")
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(
        "Add shift",
        onClick = savingClick {
          val hours = Work.readHours(shiftStart, shiftEnd)
          if (hours == null) {
            shiftStatus = Work.TIMES_HINT
          } else {
            run({ evening.addShift(shiftDate, hours.first, hours.second) }, { shiftStatus = it }) { reply ->
              if (!reply.isAnswer) {
                shiftStart = ""
                shiftEnd = ""
              }
            }
          }
        },
      )
      OutlinedButton("Day off", onClick = savingClick { run({ evening.setDayOff(shiftDate) }, { shiftStatus = it }) })
    }
    Appearing(shiftStatus?.takeIf { it.isNotEmpty() }) { StatusNote(it) }
  }

  Column(Modifier.padding(top = 14.dp)) {
    CheckRow("I work from home", remote, onCheckedChange = { on -> run({ evening.setWorkFromHome(on) }, { workStatus = null }) }, last = true)
  }
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End)) {
    Note(Work.REMOTE_NOTE, Modifier.padding(top = 8.dp))
    FieldLabel("Hourly pay, for estimating paychecks from your shifts")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      MoneyField(rateText, { rateText = it }, Modifier.width(140.dp), hint = "20.00", description = "Hourly pay in dollars")
      OutlinedButton(
        "Save",
        onClick = savingClick {
          rateHint = null
          // Something the box can't use is answered under it with an example, as on the PC.
          // A comma can be the decimal mark ("15,50"), and a rate that could be two ("1,000") is asked about.
          run({ evening.setHourlyRate(TypedMoney.cents(rateText, Work::parseCents)) }, { workStatus = null }) { reply ->
            if (reply.isAnswer) rateHint = TypedMoney.problem(rateText, Work.RATE_HINT, Work::parseCents) else workStatus = reply.text
          }
        },
        description = "Save hourly pay",
      )
    }
    Appearing(rateHint?.takeIf { it.isNotEmpty() }) { StatusNote(it) }
    Appearing(workStatus?.takeIf { it.isNotEmpty() }) { StatusNote(it) }
    MoneyNumberField(MoneyNumber.TakeHome, MoneyNumbers.TAKE_HOME_LABEL, "Take-home share in percent", "Save take-home share", numbers, evening, after)
    Note(MoneyNumbers.TAKE_HOME_NOTE, Modifier.padding(top = 8.dp))
    MoneyNumberField(MoneyNumber.PayLag, MoneyNumbers.PAY_LAG_LABEL, "Days from the end of a pay period to payday", "Save days to payday", numbers, evening, after)
  }
}

/** A saved line with its ×, as the PC's WorkRowTemplate. */
@Composable
private fun WorkRow(text: String, removeLabel: String, onRemove: () -> Unit) {
  PanelLine(text, trailing = { LinkButton("×", onRemove, description = removeLabel) })
}

/** A field's label over it, as the PC's FieldLabel. */
@Composable
internal fun FieldLabel(text: String, modifier: Modifier = Modifier) {
  Words(text, WaypointTheme.type.labelMedium, modifier.padding(top = 14.dp, bottom = 6.dp), color = WaypointTheme.colors.secondaryText)
}

/** How a save went, under the part it was made in. */
@Composable
private fun StatusNote(text: String) {
  if (text.isNotEmpty()) StatusWords(text)
}
