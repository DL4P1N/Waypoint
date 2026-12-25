package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.BedtimeSettings
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.common.TickBox
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalTime
import kotlinx.datetime.toJavaLocalTime

object BedtimeTags {
  const val TONIGHT = "bedtime-tonight"
  const val REMINDERS = "bedtime-reminders"
  const val SLEEP = "bedtime-sleep"
  const val READY = "bedtime-ready"
  const val LATEST = "bedtime-latest"
  const val EVENING_ON = "bedtime-evening-on"
  const val EVENING_NAME = "bedtime-evening-name"
  const val WIND_DOWN_ON = "bedtime-wind-down-on"
  const val WIND_DOWN_NAME = "bedtime-wind-down-name"
  const val QUIET = "bedtime-quiet"
  const val STEPS = "bedtime-steps"
  const val SAVE = "bedtime-save"
  const val NOTE = "bedtime-note"
}

/** The PC's words for the Bedtime section. */
object BedtimeWords {
  const val SAVED = "Bedtime saved."
  const val REMINDERS = "Bedtime reminders"
  const val REMINDERS_NOTE = "Off means nothing about bedtime is sent on any of your devices."
  const val SLEEP_HINT = "Hours of sleep should be a number, like 8 or 7.5."
  const val READY_HINT = "Minutes to get ready should be a whole number, like 45."
  const val STEPS_LABEL = "Wind-down steps, each with its own reminder. Tick to turn one on, and name it."
  const val QUIET = "Quiet evening: hold the summaries after the wrap-up"
  const val EXTRA = "Extra routine steps, one per line"
  const val SAVE_NOTE = "The reminders and switches are saved as soon as you tap them. Save keeps the times, the step names, and the routine steps."
  const val GENTLE = "Bedtime only ever sends notifications, on nights before an early class or shift. Nothing is locked, and any night can be skipped."
}

/**
 * Settings, Bedtime: the PC's section. Ticks save straight away; the times, the step names and the routine steps
 * wait for Save, as on the PC. Late-night check-ins are only on the PC, so they aren't here, but a value saved on
 * the PC is kept as it is.
 */
@Composable
fun BedtimeSection(titled: Boolean = true) {
  val app = WaypointApp.of(LocalContext.current)
  val data = app.evening
  val choices by remember(data) { data.observeChoices() }.collectAsStateWithLifecycle(null)
  val reminders by remember(data) { data.observeReminders() }.collectAsStateWithLifecycle(null)
  var tonight by remember { mutableStateOf("") }
  LaunchedEffect(choices, reminders) {
    while (true) {
      tonight = data.describeTonight()
      delay(60_000)
    }
  }
  val saved = choices ?: return
  BedtimeSectionContent(
    settings = saved.applyTo(BedtimeSettings()).copy(reminders = reminders ?: return),
    saved = saved,
    tonight = tonight,
    titled = titled,
    setReminders = { on ->
      data.setReminders(on)
      app.alarms.rearm()
    },
    save = { next ->
      data.setChoices(next).also {
        if (it == null) {
          app.alarms.rearm()
          tonight = data.describeTonight()
        }
      }
    },
  )
}

/** [save] returns why the choices weren't saved, or null once they are. */
@Composable
fun BedtimeSectionContent(settings: BedtimeSettings, saved: BedtimeChoices, tonight: String, titled: Boolean = true, setReminders: suspend (Boolean) -> Unit = {}, save: suspend (BedtimeChoices) -> String?) {
  val scope = rememberCoroutineScope()
  var sleep by remember { mutableStateOf(showHours(settings.sleepHours)) }
  var ready by remember { mutableStateOf(settings.readyMinutes.toString()) }
  var latest by remember { mutableStateOf(settings.latestBedtime?.let(::clock).orEmpty()) }
  var eveningName by remember { mutableStateOf(settings.eveningStepLabel()) }
  var windDownName by remember { mutableStateOf(settings.windDownStepLabel()) }
  var steps by remember { mutableStateOf(settings.routineSteps.orEmpty().joinToString("\n")) }
  var note by remember { mutableStateOf<String?>(null) }
  // What the boxes showed when last filled from what's saved. While they still show it, nothing was typed there, so a
  // change saved elsewhere (a tick, or sync from the PC) fills them again; anything typed stays until Save, as on the PC.
  var filled by remember { mutableStateOf(boxes(settings)) }
  LaunchedEffect(settings) {
    val now = listOf(sleep, ready, latest, eveningName, windDownName, steps)
    val fresh = boxes(settings)
    if (now == filled && fresh != filled) {
      sleep = fresh[0]
      ready = fresh[1]
      latest = fresh[2]
      eveningName = fresh[3]
      windDownName = fresh[4]
      steps = fresh[5]
    }
    filled = fresh
  }

  // A tick saves straight away, with the times and steps as they were saved, so anything typed still waits for Save.
  fun tick(change: (BedtimeChoices) -> BedtimeChoices) {
    val whole =
      BedtimeChoices(
        settings.sleepHours,
        settings.readyMinutes,
        settings.latestBedtime?.let(BedtimeChoices::formatTime),
        settings.eveningStepMinutes != null,
        settings.windDownStepMinutes != null,
        settings.routineSteps.orEmpty(),
        settings.quietAfterWrapUp,
        settings.lateCheckIns,
        settings.eveningStepName,
        settings.windDownStepName,
      )
    scope.launch {
      val problem = save(change(whole))
      note = problem
    }
  }

  Column {
    if (titled) SettingsSectionTitle("Bedtime") else Spacer(Modifier.height(14.dp))
    AppearWith(tonight.takeIf { it.isNotEmpty() }) { Note(it, Modifier.padding(bottom = 4.dp).testTag(BedtimeTags.TONIGHT)) }
    CheckRow(BedtimeWords.REMINDERS, checked = settings.reminders, onCheckedChange = { on -> scope.launch { setReminders(on) } }, modifier = Modifier.testTag(BedtimeTags.REMINDERS))
    Note(BedtimeWords.REMINDERS_NOTE)
    Note(BedtimeWords.GENTLE, Modifier.padding(bottom = 4.dp))
    // Bottom-aligned, so the boxes line up when a label takes two lines.
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f)) {
        FieldLabel("Hours of sleep")
        WaypointField(sleep, { sleep = it }, "8", Modifier.fillMaxWidth().testTag(BedtimeTags.SLEEP), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
      }
      Column(Modifier.weight(1f)) {
        FieldLabel("Minutes to get ready")
        WaypointField(ready, { ready = it }, "45", Modifier.fillMaxWidth().testTag(BedtimeTags.READY), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
      }
      Column(Modifier.weight(1f)) {
        FieldLabel("Latest bedtime")
        WaypointField(latest, { latest = it }, "1:00 AM", Modifier.fillMaxWidth().testTag(BedtimeTags.LATEST))
      }
    }

    FieldLabel(BedtimeWords.STEPS_LABEL)
    StepRow(
      on = settings.eveningStepMinutes != null,
      onTick = { on -> tick { it.copy(eveningStep = on) } },
      name = eveningName,
      onName = { eveningName = it },
      hint = BedtimeSettings.DEFAULT_EVENING_STEP_NAME,
      what = "First wind-down step",
      tickTag = BedtimeTags.EVENING_ON,
      nameTag = BedtimeTags.EVENING_NAME,
    )
    StepRow(
      on = settings.windDownStepMinutes != null,
      onTick = { on -> tick { it.copy(windDownStep = on) } },
      name = windDownName,
      onName = { windDownName = it },
      hint = BedtimeSettings.DEFAULT_WIND_DOWN_STEP_NAME,
      what = "Second wind-down step",
      tickTag = BedtimeTags.WIND_DOWN_ON,
      nameTag = BedtimeTags.WIND_DOWN_NAME,
    )
    CheckRow(
      BedtimeWords.QUIET,
      checked = settings.quietAfterWrapUp,
      onCheckedChange = { on -> tick { it.copy(quietAfterWrapUp = on) } },
      modifier = Modifier.padding(top = 8.dp).testTag(BedtimeTags.QUIET),
    )

    FieldLabel(BedtimeWords.EXTRA)
    WaypointField(steps, { steps = it }, "", Modifier.fillMaxWidth().heightIn(min = 88.dp).testTag(BedtimeTags.STEPS), singleLine = false)

    SecondaryButton(
      "Save",
      onClick = {
        val problem = typedProblem(sleep, ready, latest)
        if (problem != null) {
          note = problem
          return@SecondaryButton
        }
        val next =
          BedtimeChoices(
            sleepHours = sleep.trim().takeIf { it.isNotEmpty() }?.let { BedtimeChoices.typedHours(it) },
            readyMinutes = ready.trim().takeIf { it.isNotEmpty() }?.toInt(),
            latestBedtime = latest.trim().takeIf { it.isNotEmpty() }?.let { BedtimeChoices.formatTime(Work.parseTime(it)!!) },
            eveningStep = settings.eveningStepMinutes != null,
            windDownStep = settings.windDownStepMinutes != null,
            routineSteps = BedtimeChoices.cleanSteps(steps.split('\n')),
            quietAfterWrapUp = settings.quietAfterWrapUp,
            lateCheckIns = saved.lateCheckIns ?: settings.lateCheckIns,
            eveningStepName = BedtimeChoices.cleanName(eveningName),
            windDownStepName = BedtimeChoices.cleanName(windDownName),
          )
        scope.launch { note = save(next) ?: BedtimeWords.SAVED }
      },
      modifier = Modifier.padding(top = 10.dp).testTag(BedtimeTags.SAVE).semantics { contentDescription = "Save bedtime" },
    )
    StatusNote(note, BedtimeTags.NOTE)
    Note(BedtimeWords.SAVE_NOTE)
  }
}

/** A wind-down step: its tick, which turns its reminder on, and its name. */
@Composable
private fun StepRow(on: Boolean, onTick: (Boolean) -> Unit, name: String, onName: (String) -> Unit, hint: String, what: String, tickTag: String, nameTag: String) {
  val interaction = remember { MutableInteractionSource() }
  Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(
      Modifier.heightIn(min = 48.dp)
        .toggleable(on, interaction, indication = null, role = Role.Checkbox, onValueChange = onTick)
        .semantics { contentDescription = "$what's reminder" }
        .testTag(tickTag),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      TickBox(on)
    }
    WaypointField(name, onName, hint, Modifier.weight(1f).testTag(nameTag).semantics { contentDescription = "$what's name" })
  }
}

private fun clock(time: LocalTime): String = Formats.time(time.toJavaLocalTime())

/** The typed boxes as the saved settings fill them: sleep, getting ready, latest bedtime, the two names, the extra steps. */
private fun boxes(settings: BedtimeSettings): List<String> =
  listOf(
    showHours(settings.sleepHours),
    settings.readyMinutes.toString(),
    settings.latestBedtime?.let(::clock).orEmpty(),
    settings.eveningStepLabel(),
    settings.windDownStepLabel(),
    settings.routineSteps.orEmpty().joinToString("\n"),
  )

/** "8" or "7.5", as the PC shows hours of sleep. */
private fun showHours(hours: Double): String = if (hours == Math.floor(hours)) hours.toLong().toString() else hours.toString()

/** What's wrong with the typed boxes, in the PC's words, or null. Blank boxes keep what was saved. */
internal fun typedProblem(sleep: String, ready: String, latest: String): String? {
  if (sleep.isNotBlank() && BedtimeChoices.typedHours(sleep) == null) return BedtimeWords.SLEEP_HINT
  if (ready.isNotBlank() && (ready.trim().toIntOrNull() == null || ready.trim().startsWith("-") || ready.trim().startsWith("+"))) return BedtimeWords.READY_HINT
  if (latest.isNotBlank() && Work.parseTime(latest) == null) return BedtimeChoices.LATEST_HINT
  return null
}
