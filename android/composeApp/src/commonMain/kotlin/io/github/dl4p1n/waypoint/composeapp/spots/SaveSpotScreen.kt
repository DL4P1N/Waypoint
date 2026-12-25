package io.github.dl4p1n.waypoint.composeapp.spots

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BackGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.TopBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.blockTaps
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.spots.SpotModel
import io.github.dl4p1n.waypoint.spots.SpotUi

/** Every target on this screen is at least this tall, as on the Edit form. */
private val Target = 48.dp

private val Sides = Modifier.padding(start = PageMargins.Start, end = PageMargins.End)

/**
 * Save my spot on the iPhone, with the Android app's fields and words: the project, where it stopped, the next step,
 * links and loose thoughts, with Save at the bottom, over the keyboard. A spot saved with no next step asks for one
 * here. The logic is the shared [SpotModel]; the shell shows this over the page while it's open.
 */
@Composable
fun SaveSpotScreen(model: SpotModel) {
  val state by model.state.collectAsState()
  val colors = WaypointTheme.colors
  val focus = LocalFocusManager.current
  // The box it was opened over (To do's capture) lets go of the keyboard.
  LaunchedEffect(Unit) { focus.clearFocus() }

  Box(Modifier.fillMaxSize().blockTaps().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      TopBar(
        lead = { SquareButton("Back", model::close, Modifier.size(Target)) { BackGlyph() } },
        label = SavedSpots.TITLE,
        labelColor = colors.text,
        heading = true,
      ) {}
      Changing(state.question, Modifier.fillMaxWidth().weight(1f)) { question ->
        Column(
          Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            // A tap beside the fields puts the keyboard away.
            .pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }
            .padding(top = 8.dp, bottom = 24.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          if (question == null) {
            SpotFields(state, model)
          } else {
            Words(question, WaypointTheme.type.bodyLarge, Sides.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
            SpotField(SavedSpots.NEXT, state.next, model::editNext, SavedSpots.NEXT_HINT)
          }
        }
      }
      Column(Modifier.fillMaxWidth().background(colors.background)) {
        Rule()
        Appearing(state.problem) { problem ->
          Words(problem, WaypointTheme.type.bodyLarge, Sides.fillMaxWidth().padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = colors.urgent)
        }
        val asking = state.question != null
        Row(Sides.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
          if (asking) OutlinedButton(SavedSpots.NOT_NOW, model::close, Modifier.heightIn(min = Target))
          PrimaryButton(
            SavedSpots.SAVE,
            {
              focus.clearFocus()
              if (asking) model.saveNext() else model.save()
            },
            Modifier.weight(1f).heightIn(min = Target),
            enabled = !state.saving && (!asking || state.next.isNotBlank()),
          )
        }
      }
    }
  }
}

@Composable
private fun SpotFields(state: SpotUi, model: SpotModel) {
  val form = state.form
  SpotField(SavedSpots.PROJECT, form.project, { model.edit(form.copy(project = it)) }, SavedSpots.PROJECT_HINT)
  SpotField(SavedSpots.STOPPED, form.stopped, { model.edit(form.copy(stopped = it)) }, SavedSpots.STOPPED_HINT)
  SpotField(SavedSpots.NEXT, form.next, { model.edit(form.copy(next = it)) }, SavedSpots.NEXT_HINT)
  SpotField(SavedSpots.LINKS, form.links, { model.edit(form.copy(links = it)) }, lines = true)
  SpotField(SavedSpots.THOUGHTS, form.thoughts, { model.edit(form.copy(thoughts = it)) }, lines = true)
}

/** One field; [lines] takes one entry a line, so its Return key starts a new one. */
@Composable
private fun SpotField(label: String, value: String, onChange: (String) -> Unit, hint: String? = null, lines: Boolean = false) {
  val height: Dp = if (lines) 72.dp else Target
  Field(
    value,
    onChange,
    Sides.fillMaxWidth(),
    label = label,
    hint = hint,
    singleLine = !lines,
    imeAction = if (lines) ImeAction.Default else ImeAction.Done,
    minHeight = height,
  )
}
