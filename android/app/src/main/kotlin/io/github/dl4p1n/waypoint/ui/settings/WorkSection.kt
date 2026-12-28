package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.CalmRows
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.budget.TypedMoney
import io.github.dl4p1n.waypoint.evening.EveningReply
import io.github.dl4p1n.waypoint.evening.WeeklyHours
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.evening.WorkDate
import io.github.dl4p1n.waypoint.evening.WorkShift
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PickDayDialog
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

object WorkTags {
  const val WEEKLY_START = "work-weekly-start"
  const val WEEKLY_END = "work-weekly-end"
  const val WEEKLY_SAVE = "work-weekly-save"
  const val WEEKLY_STATUS = "work-weekly-status"
  const val SHIFT_DATE = "work-shift-date"
  const val SHIFT_START = "work-shift-start"
  const val SHIFT_END = "work-shift-end"
  const val ADD_SHIFT = "work-add-shift"
  const val DAY_OFF = "work-day-off"
  const val SHIFT_STATUS = "work-shift-status"
  const val REMOTE = "work-remote"
  const val RATE = "work-rate"
  const val RATE_SAVE = "work-rate-save"
  const val RATE_HINT = "work-rate-hint"
  const val STATUS = "work-status"

  fun day(day: DayOfWeek) = "work-day-${day.name.lowercase()}"
}

/** What the Work section can do. The app's goes to the shared EveningStore; tests give their own. */
interface WorkActions {
  suspend fun setWeekly(days: List<DayOfWeek>, start: LocalTime, end: LocalTime): EveningReply

  suspend fun removeWeekly(day: DayOfWeek): EveningReply

  suspend fun putWeeklyBack(hours: WeeklyHours): EveningReply

  suspend fun addShift(date: LocalDate, start: LocalTime, end: LocalTime): EveningReply

  suspend fun setDayOff(date: LocalDate): EveningReply

  suspend fun removeDate(date: LocalDate): EveningReply

  suspend fun putDatesBack(dates: List<WorkDate>): EveningReply

  suspend fun setWorkFromHome(remote: Boolean): EveningReply

  suspend fun setHourlyRate(cents: Long?): EveningReply

  suspend fun setMoneyNumber(which: MoneyNumber, typed: String): EveningReply
}

/**
 * Settings, Work hours: the PC's section. There's no commute box: working from home is the one switch for it, so
 * nothing says to leave for work. Every change is used by bedtime straight away.
 */
@Composable
fun WorkSection() {
  val app = WaypointApp.of(LocalContext.current)
  val data = app.evening
  val today = data.now().date
  val weekly by remember(data) { data.observeWeekly() }.collectAsStateWithLifecycle(emptyList())
  val dates by remember(data, today) { data.observeDates(today) }.collectAsStateWithLifecycle(emptyList())
  val commute by remember(data) { data.observePreference(Work.COMMUTE_KEY) }.collectAsStateWithLifecycle(null)
  val rate by remember(data) { data.observePreference(Work.HOURLY_RATE_KEY) }.collectAsStateWithLifecycle(null)
  val numbers by remember(data) { data.observeMoneyNumbers() }.collectAsStateWithLifecycle(MoneyNumbers.USUAL)
  val actions =
    remember(data) {
      object : WorkActions {
        override suspend fun setWeekly(days: List<DayOfWeek>, start: LocalTime, end: LocalTime) = data.setWeekly(days, start, end).also { app.alarms.rearm() }

        override suspend fun removeWeekly(day: DayOfWeek) = data.removeWeekly(day).also { app.alarms.rearm() }

        override suspend fun putWeeklyBack(hours: WeeklyHours) = data.putWeeklyBack(hours).also { app.alarms.rearm() }

        override suspend fun addShift(date: LocalDate, start: LocalTime, end: LocalTime) = data.addShift(date, start, end).also { app.alarms.rearm() }

        override suspend fun setDayOff(date: LocalDate) = data.setDayOff(date).also { app.alarms.rearm() }

        override suspend fun removeDate(date: LocalDate) = data.removeDate(date).also { app.alarms.rearm() }

        override suspend fun putDatesBack(dates: List<WorkDate>) = data.putDatesBack(dates).also { app.alarms.rearm() }

        override suspend fun setWorkFromHome(remote: Boolean) = data.setWorkFromHome(remote).also { app.alarms.rearm() }

        override suspend fun setHourlyRate(cents: Long?) = data.setHourlyRate(cents)

        override suspend fun setMoneyNumber(which: MoneyNumber, typed: String) = data.setMoneyNumber(which, typed)
      }
    }
  WorkSectionContent(
    weekly = weekly,
    dates = dates,
    remote = (Work.readCommute(commute) ?: WorkShift.DEFAULT_COMMUTE_MINUTES) == 0,
    // Empty until a rate is set; the box's hint shows an example.
    rateCents = Work.readRate(rate),
    today = today,
    actions = actions,
    numbers = numbers,
  )
}

/** A removed row, kept for Undo, with the part of the section its reply goes under. */
private class Removed(val text: String, val undo: suspend () -> EveningReply, val show: (String) -> Unit)

@Composable
fun WorkSectionContent(
  weekly: List<WeeklyHours>,
  dates: List<WorkDate>,
  remote: Boolean,
  rateCents: Long?,
  today: LocalDate,
  actions: WorkActions,
  numbers: MoneyNumbers = MoneyNumbers.USUAL,
) {
  val scope = rememberCoroutineScope()
  val picked = remember { mutableStateListOf<DayOfWeek>() }
  var weeklyStart by remember { mutableStateOf("") }
  var weeklyEnd by remember { mutableStateOf("") }
  var weeklyStatus by remember { mutableStateOf<String?>(null) }
  var shiftDate by remember { mutableStateOf(today) }
  var picking by remember { mutableStateOf(false) }
  var shiftStart by remember { mutableStateOf("") }
  var shiftEnd by remember { mutableStateOf("") }
  var shiftStatus by remember { mutableStateOf<String?>(null) }
  var rateText by remember(rateCents) { mutableStateOf(Work.rateText(rateCents)) }
  var rateHint by remember { mutableStateOf<String?>(null) }
  var workStatus by remember { mutableStateOf<String?>(null) }
  var removed by remember { mutableStateOf<Removed?>(null) }

  fun run(change: suspend () -> EveningReply, show: (String) -> Unit, after: (EveningReply) -> Unit = {}) {
    removed = null
    scope.launch {
      val reply = change()
      show(reply.text)
      after(reply)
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
    }
  }

  Column {
    SettingsSectionTitle("Work hours")
    AppearWith(removed) { bar ->
      UndoBar(
        message = bar.text,
        action = "Undo",
        onAction = { run(bar.undo, bar.show) },
        onClose = { removed = null },
        modifier = Modifier.padding(bottom = 10.dp),
      )
    }
    Appear(weekly.isEmpty()) { Note(Work.NO_WEEKLY, Modifier.padding(bottom = 6.dp)) }
    CalmRows(weekly, key = { it }) { hours ->
      WorkRow(Work.weeklyRow(hours), Work.weeklyRemoveLabel(hours)) {
        remove({ actions.removeWeekly(hours.day) }, { actions.putWeeklyBack(hours) }) { weeklyStatus = it }
      }
    }

    FieldLabel("Regular hours: pick the days, then the times")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      for (day in Work.WEEK) {
        ChoiceChip(
          text = Work.dayName(day).take(3),
          selected = day in picked,
          onClick = { if (day in picked) picked.remove(day) else picked.add(day) },
          modifier = Modifier.testTag(WorkTags.day(day)).semantics { contentDescription = Work.dayName(day) },
        )
      }
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      WaypointField(weeklyStart, { weeklyStart = it }, "Starts, or 9-5", Modifier.weight(1f).testTag(WorkTags.WEEKLY_START))
      WaypointField(weeklyEnd, { weeklyEnd = it }, "Ends", Modifier.weight(1f).testTag(WorkTags.WEEKLY_END))
      SecondaryButton(
        "Save",
        onClick = {
          val days = Work.WEEK.filter { it in picked }
          val hours = Work.readHours(weeklyStart, weeklyEnd)
          when {
            days.isEmpty() -> weeklyStatus = Work.PICK_A_DAY
            hours == null -> weeklyStatus = Work.TIMES_HINT
            else ->
              run({ actions.setWeekly(days, hours.first, hours.second) }, { weeklyStatus = it }) { reply ->
                // The days stay picked, so the same days can be given other hours straight after.
                if (!reply.isAnswer) {
                  weeklyStart = ""
                  weeklyEnd = ""
                }
              }
          }
        },
        modifier = Modifier.testTag(WorkTags.WEEKLY_SAVE).semantics { contentDescription = "Save regular hours" },
      )
    }
    StatusNote(weeklyStatus, WorkTags.WEEKLY_STATUS)

    FieldLabel("One-off shifts and days off")
    Appear(dates.isEmpty()) { Note(Work.NO_DATES, Modifier.padding(bottom = 6.dp)) }
    val sameDays = dates.groupBy { it.date }
    CalmRows(dates, key = { it }) { entry ->
      val date = entry.date
      WorkRow(Work.dateRow(entry), Work.dateRemoveLabel(date)) {
        remove({ actions.removeDate(date) }, { actions.putDatesBack(sameDays[date] ?: listOf(entry)) }) { shiftStatus = it }
      }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      SecondaryButton(Work.shiftDateButton(shiftDate), onClick = { picking = true }, modifier = Modifier.testTag(WorkTags.SHIFT_DATE))
      WaypointField(shiftStart, { shiftStart = it }, "Starts, or 9-5", Modifier.weight(1f).testTag(WorkTags.SHIFT_START))
      WaypointField(shiftEnd, { shiftEnd = it }, "Ends", Modifier.weight(1f).testTag(WorkTags.SHIFT_END))
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SecondaryButton(
        "Add shift",
        onClick = {
          val hours = Work.readHours(shiftStart, shiftEnd)
          if (hours == null) {
            shiftStatus = Work.TIMES_HINT
          } else {
            run({ actions.addShift(shiftDate, hours.first, hours.second) }, { shiftStatus = it }) { reply ->
              if (!reply.isAnswer) {
                shiftStart = ""
                shiftEnd = ""
              }
            }
          }
        },
        quiet = true,
        modifier = Modifier.testTag(WorkTags.ADD_SHIFT),
      )
      SecondaryButton("Day off", onClick = { run({ actions.setDayOff(shiftDate) }, { shiftStatus = it }) }, quiet = true, modifier = Modifier.testTag(WorkTags.DAY_OFF))
    }
    StatusNote(shiftStatus, WorkTags.SHIFT_STATUS)

    CheckRow(
      "I work from home",
      checked = remote,
      onCheckedChange = { on -> run({ actions.setWorkFromHome(on) }, { workStatus = null }) },
      modifier = Modifier.padding(top = 14.dp).testTag(WorkTags.REMOTE),
    )
    Note(Work.REMOTE_NOTE)

    FieldLabel("Hourly pay, for estimating paychecks from your shifts")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      WaypointField(
        rateText,
        { rateText = it },
        "20.00",
        Modifier.width(140.dp).testTag(WorkTags.RATE).semantics { contentDescription = "Hourly pay in dollars" },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
      )
      SecondaryButton(
        "Save",
        onClick = {
          rateHint = null
          // Something the box can't use is answered under it with an example, as on the PC.
          // A comma can be the decimal mark ("15,50"), and a rate that could be two ("1,000") is asked about.
          run({ actions.setHourlyRate(TypedMoney.cents(rateText, Work::parseCents)) }, { workStatus = null }) { reply ->
            if (reply.isAnswer) rateHint = TypedMoney.problem(rateText, Work.RATE_HINT, Work::parseCents) else workStatus = reply.text
          }
        },
        modifier = Modifier.testTag(WorkTags.RATE_SAVE).semantics { contentDescription = "Save hourly pay" },
      )
    }
    StatusNote(rateHint, WorkTags.RATE_HINT)
    StatusNote(workStatus, WorkTags.STATUS)

    MoneyNumberField(MoneyNumber.TakeHome, MoneyNumbers.TAKE_HOME_LABEL, "Take-home share in percent", "Save take-home share", numbers, actions::setMoneyNumber)
    Note(MoneyNumbers.TAKE_HOME_NOTE)
    MoneyNumberField(MoneyNumber.PayLag, MoneyNumbers.PAY_LAG_LABEL, "Days from the end of a pay period to payday", "Save days to payday", numbers, actions::setMoneyNumber)
  }

  if (picking) {
    PickDayDialog(
      title = "Work",
      initial = shiftDate.toJavaLocalDate(),
      today = today.toJavaLocalDate(),
      onPicked = { date, _ ->
        shiftDate = date.toKotlinLocalDate()
        picking = false
      },
      onDismiss = { picking = false },
      asksForTime = false,
      confirm = "Choose",
    )
  }
}

/** A saved line with its remove button, as the PC's WorkRowTemplate. */
@Composable
private fun WorkRow(text: String, removeLabel: String, onRemove: () -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text, modifier = Modifier.weight(1f))
    LinkButton("×", onRemove, Modifier.semantics { contentDescription = removeLabel })
  }
}

/** A field's label over it, as the PC's FieldLabel. */
@Composable
internal fun FieldLabel(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

/** How a save went, under the part it was made in. */
@Composable
internal fun StatusNote(text: String?, tag: String?) {
  // A note fades and lifts in as it's said, and folds away once it's gone.
  AppearWith(text?.takeIf { it.isNotEmpty() }) { shown ->
    Note(shown, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.then(if (tag != null) Modifier.testTag(tag) else Modifier))
  }
}
