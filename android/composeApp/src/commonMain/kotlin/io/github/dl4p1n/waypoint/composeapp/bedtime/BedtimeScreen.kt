package io.github.dl4p1n.waypoint.composeapp.bedtime

import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.Loaded
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.Figure
import io.github.dl4p1n.waypoint.composeapp.ui.Figures
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.SubLine
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBarHost
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.composeapp.ui.savingClick
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.BedtimePlan
import io.github.dl4p1n.waypoint.evening.BedtimeRoutine
import io.github.dl4p1n.waypoint.evening.BedtimeSettings
import io.github.dl4p1n.waypoint.evening.BedtimeStatus
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlin.math.floor
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalTime

/** The Android app's words for the Bedtime page (its BedtimeWords, the Tonight card's buttons and Home's Tonight). */
object BedtimeWords {
  const val TITLE = "Bedtime"
  const val TONIGHT = "Tonight"
  const val TONIGHT_LIST = "Tonight's list"
  const val SETTINGS = "Times and steps"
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
  const val NOT_NOW = "Not now"
  const val SKIP_TONIGHT = "Skip tonight"
  const val WIND_DOWN = "start winding down"

  /** "11:30 PM" with its unit apart, for a figure: ("11:30", "PM"). */
  fun figureTime(time: LocalTime): Pair<String, String?> = TodoWords.time(time).split(' ', limit = 2).let { it[0] to it.getOrNull(1) }

  /** Under tonight's bedtime: "bedtime  ·  CS 101 at 9:00 AM", or "bedtime  ·  work at 7:00 AM". */
  fun bedtimeLabel(plan: BedtimePlan): String {
    val shift = plan.shift
    val first = plan.first
    val morning =
      when {
        shift != null -> "work at ${TodoWords.time(shift.start)}"
        first != null -> "${first.title} at ${TodoWords.time(first.start.time)}"
        else -> null
      }
    return listOfNotNull("bedtime", morning).joinToString("  ·  ")
  }

  /** "8" or "7.5", as the PC shows hours of sleep. */
  fun showHours(hours: Double): String = if (hours == floor(hours)) hours.toLong().toString() else hours.toString()

  /** What's wrong with the typed boxes, in the PC's words, or null. Blank boxes keep what was saved. */
  fun typedProblem(sleep: String, ready: String, latest: String): String? {
    if (sleep.isNotBlank() && BedtimeChoices.typedHours(sleep) == null) return SLEEP_HINT
    if (ready.isNotBlank() && (ready.trim().toIntOrNull() == null || ready.trim().startsWith("-") || ready.trim().startsWith("+"))) return READY_HINT
    if (latest.isNotBlank() && Work.parseTime(latest) == null) return BedtimeChoices.LATEST_HINT
    return null
  }
}

/**
 * Bedtime, from More: tonight's plan, as Home's Tonight shows it (bed by, and when the wind-down starts), the line
 * Settings says about tonight, and during the wind-down tonight's list to check off with Not now and Skip tonight, as
 * the Android app's Tonight card; then the Android app's Bedtime settings (BedtimeSection): hours of sleep, minutes to
 * get ready, the latest bedtime, the two wind-down steps (a tick turns each one's reminder on, and they're named),
 * Quiet evening, and extra routine steps. Bedtime reminders turns every one of them off or on, here and on the paired
 * devices. Ticks save straight away; the typed boxes wait for Save, as on the PC.
 * Gentle only: nothing here locks anything. [onSaveSpot] opens Save my spot, from tonight's list.
 */
@Composable
fun BedtimeScreen(model: BedtimeModel, topBar: PageBar, onSaveSpot: (() -> Unit)? = null) {
  val state by model.state.collectAsState()
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxSize().background(colors.background)) {
    topBar(BedtimeWords.TITLE) {}
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
      PageTitle(BedtimeWords.TONIGHT)
      // Tonight and the settings fade in once they're read.
      Loaded(state.snapshot != null) {
        val snapshot = state.snapshot ?: return@Loaded
        Column {
          Column(Modifier.animateContentSize(Motion.calm(Motion.MEDIUM))) {
            SubLine(snapshot.tonightLine)
            Appearing(state.schoolNight) { night -> NightFigures(night, Modifier.padding(top = 14.dp)) }
            TonightList(snapshot.tonight, state.schoolNight, model, onSaveSpot = onSaveSpot)
          }
          CheckRow(BedtimeWords.REMINDERS, snapshot.settings.reminders, model::setReminders, last = true)
          Note(BedtimeWords.REMINDERS_NOTE, Modifier.padding(top = 4.dp))
          Note(BedtimeWords.GENTLE, Modifier.padding(top = 16.dp))
          GroupHeading(BedtimeWords.SETTINGS)
          BedtimeForm(snapshot.settings, snapshot.choices, save = model::save)
        }
      }
    }
    UndoBarHost(state.bar, onAction = {}, onClose = model::closeBar)
  }
}

/**
 * Home's Tonight, on a night with a morning to get up for: the heading with its link to Bedtime, the figures, and
 * during the wind-down tonight's list with Save my spot, Not now and Skip tonight. Nothing on other nights.
 */
@Composable
fun TonightSection(model: BedtimeModel, onOpen: () -> Unit, onSaveSpot: (() -> Unit)? = null) {
  val state by model.state.collectAsState()
  Appearing(state.schoolNight) { night ->
    Column(Modifier.animateContentSize(Motion.calm(Motion.MEDIUM))) {
      GroupHeading(BedtimeWords.TONIGHT) { HeadingLink(BedtimeWords.TITLE, onOpen) }
      NightFigures(night)
      TonightList(state.snapshot?.tonight, night, model, offerSkip = false, onSaveSpot = onSaveSpot)
    }
  }
}

/** Bed by, and when the wind-down starts, as the figures strip. */
@Composable
private fun NightFigures(night: NightAhead, modifier: Modifier = Modifier) {
  val (bed, bedUnit) = BedtimeWords.figureTime(night.plan.bedtime.time)
  val cells =
    listOfNotNull(
      Figure(bed, BedtimeWords.bedtimeLabel(night.plan), unit = bedUnit),
      night.windDownAt?.let { at ->
        val (time, unit) = BedtimeWords.figureTime(at.time)
        Figure(time, BedtimeWords.WIND_DOWN, unit = unit)
      },
    )
  Figures(cells, modifier)
}

/**
 * Tonight's list during the wind-down, each step a box to check off by hand (a notification never checks one), then
 * Save my spot, Not now and Skip tonight. Before the wind-down, on a night with a morning and reminders on, [offerSkip] offers Skip
 * tonight alone.
 * Once the night is skipped, it says so instead.
 */
@Composable
private fun TonightList(status: BedtimeStatus?, night: NightAhead?, model: BedtimeModel, offerSkip: Boolean = true, onSaveSpot: (() -> Unit)? = null) {
  Appearing(status) { shown ->
    Column {
      GroupHeading(BedtimeWords.TONIGHT_LIST)
      shown.steps.forEachIndexed { index, step ->
        CheckRow(step.label, step.done, { model.markStep(step.label, it) }, last = index == shown.steps.lastIndex)
      }
      Changing(night?.skipped == true) { skipped ->
        if (skipped) {
          Note(BedtimeRoutine.SKIPPED, Modifier.padding(top = 12.dp))
        } else {
          Buttons {
            if (onSaveSpot != null) OutlinedButton(SavedSpots.TITLE, onSaveSpot, small = true)
            OutlinedButton(BedtimeWords.NOT_NOW, model::notNow, small = true)
            OutlinedButton(BedtimeWords.SKIP_TONIGHT, model::skipTonight, small = true)
          }
        }
      }
    }
  }
  Appearing(night?.takeIf { status == null && offerSkip && it.windDownAt != null }) { shown ->
    Changing(shown.skipped) { skipped ->
      if (skipped) Note(BedtimeRoutine.SKIPPED, Modifier.padding(top = 12.dp))
      else Buttons { OutlinedButton(BedtimeWords.SKIP_TONIGHT, model::skipTonight, small = true) }
    }
  }
}

@Composable
private fun Buttons(content: @Composable () -> Unit) {
  // Three of them don't fit side by side on a narrow phone, or with larger text.
  FlowRow(
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    content()
  }
}

/** Quiet words under the page's other parts, 16 dp in. */
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
  Words(text, WaypointTheme.type.bodyMedium, modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End), color = WaypointTheme.colors.secondaryText)
}

/** A heading's link to its page ("Bedtime ›"), quiet and underlined, a full 44 dp target, as Home's. */
@Composable
private fun RowScope.HeadingLink(page: String, onClick: () -> Unit) {
  Box(
    Modifier.heightIn(min = 44.dp).focusOutline().clickable(onClickLabel = "Open $page", role = Role.Button, onClick = onClick).padding(start = 12.dp),
    contentAlignment = Alignment.CenterEnd,
  ) {
    Words("$page ›", WaypointTheme.type.labelMedium.copy(textDecoration = TextDecoration.Underline), color = WaypointTheme.colors.secondaryText, maxLines = 1)
  }
}

/**
 * The Android app's Bedtime settings. [save] returns why the choices weren't saved, or null once they are. A tick
 * saves straight away with the times and steps as they were saved, so anything typed still waits for Save. While a
 * box still shows what was saved, a change saved elsewhere (a tick, or sync from the PC) fills it again.
 */
@Composable
private fun BedtimeForm(settings: BedtimeSettings, saved: BedtimeChoices, save: suspend (BedtimeChoices) -> String?) {
  val scope = rememberCoroutineScope()
  var sleep by remember { mutableStateOf(BedtimeWords.showHours(settings.sleepHours)) }
  var ready by remember { mutableStateOf(settings.readyMinutes.toString()) }
  var latest by remember { mutableStateOf(settings.latestBedtime?.let(TodoWords::time).orEmpty()) }
  var eveningName by remember { mutableStateOf(settings.eveningStepLabel()) }
  var windDownName by remember { mutableStateOf(settings.windDownStepLabel()) }
  var steps by remember { mutableStateOf(settings.routineSteps.orEmpty().joinToString("\n")) }
  var note by remember { mutableStateOf<String?>(null) }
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
    scope.launch { note = save(change(whole)) }
  }

  val boxModifier = Modifier.padding(start = PageMargins.Start, end = PageMargins.End)
  Column(Modifier.fillMaxWidth()) {
    // Bottom-aligned, so the boxes line up when a label takes two lines.
    Row(boxModifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
      Field(sleep, { sleep = it }, Modifier.weight(1f), label = "Hours of sleep", hint = "8", keyboardType = KeyboardType.Decimal, capitalization = KeyboardCapitalization.None)
      Field(ready, { ready = it }, Modifier.weight(1f), label = "Minutes to get ready", hint = "45", keyboardType = KeyboardType.Number, capitalization = KeyboardCapitalization.None)
      Field(latest, { latest = it }, Modifier.weight(1f), label = "Latest bedtime", hint = "1:00 AM", capitalization = KeyboardCapitalization.None)
    }

    Words(BedtimeWords.STEPS_LABEL, WaypointTheme.type.labelMedium, boxModifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), color = WaypointTheme.colors.secondaryText)
    StepRow(
      on = settings.eveningStepMinutes != null,
      onTick = { on -> tick { it.copy(eveningStep = on) } },
      name = eveningName,
      onName = { eveningName = it },
      hint = BedtimeSettings.DEFAULT_EVENING_STEP_NAME,
      what = "First wind-down step",
    )
    StepRow(
      on = settings.windDownStepMinutes != null,
      onTick = { on -> tick { it.copy(windDownStep = on) } },
      name = windDownName,
      onName = { windDownName = it },
      hint = BedtimeSettings.DEFAULT_WIND_DOWN_STEP_NAME,
      what = "Second wind-down step",
    )
    Spacer(Modifier.height(8.dp))
    CheckRow(BedtimeWords.QUIET, settings.quietAfterWrapUp, { on -> tick { it.copy(quietAfterWrapUp = on) } }, last = true)

    Field(
      steps,
      { steps = it },
      boxModifier.fillMaxWidth().padding(top = 18.dp),
      label = BedtimeWords.EXTRA,
      singleLine = false,
      maxLines = 8,
      imeAction = ImeAction.Default,
    )

    PrimaryButton(
      "Save",
      onClick = savingClick {
        val problem = BedtimeWords.typedProblem(sleep, ready, latest)
        if (problem != null) {
          note = problem
        } else {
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
        }
      },
      modifier = boxModifier.padding(top = 14.dp).semantics { contentDescription = "Save bedtime" },
    )
    Appearing(note) { Note(it, Modifier.padding(top = 10.dp)) }
    Note(BedtimeWords.SAVE_NOTE, Modifier.padding(top = 10.dp))
  }
}

/** A wind-down step: its tick, which turns its reminder on, and its name. */
@Composable
private fun StepRow(on: Boolean, onTick: (Boolean) -> Unit, name: String, onName: (String) -> Unit, hint: String, what: String) {
  Row(
    Modifier.fillMaxWidth().padding(start = PageMargins.Start - 13.dp, end = PageMargins.End, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Box(
      Modifier.size(44.dp).focusOutline().toggleable(on, role = Role.Checkbox, onValueChange = onTick).semantics { contentDescription = "$what's reminder" },
      contentAlignment = Alignment.Center,
    ) {
      TickBox(on)
    }
    Field(name, onName, Modifier.weight(1f), hint = hint, description = "$what's name")
  }
}

/** The typed boxes as the saved settings fill them: sleep, getting ready, latest bedtime, the two names, the extra steps. */
private fun boxes(settings: BedtimeSettings): List<String> =
  listOf(
    BedtimeWords.showHours(settings.sleepHours),
    settings.readyMinutes.toString(),
    settings.latestBedtime?.let(TodoWords::time).orEmpty(),
    settings.eveningStepLabel(),
    settings.windDownStepLabel(),
    settings.routineSteps.orEmpty().joinToString("\n"),
  )
