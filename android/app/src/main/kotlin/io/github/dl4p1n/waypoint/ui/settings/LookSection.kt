package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object LookTags {
  const val THEMES = "look-themes"

  fun theme(theme: AccentTheme) = "look-theme-${theme.key}"
}

/** The PC's words under Look's title. */
const val SAVED_AS_YOU_GO = "Changes here are saved as soon as you make them."

/**
 * Settings, Look: the PC's accent themes, each with its swatch. Picking one recolours the whole app at once and is
 * saved straight away. The PC's sound for reminder cards isn't here: on the phone, a notification's sound is set in
 * Android's own settings for the app.
 */
@Composable
fun LookSection() {
  val look = WaypointApp.of(LocalContext.current).look
  val accent by look.accent.collectAsStateWithLifecycle()
  LookSection(accent, look::setAccent)
}

@Composable
fun LookSection(accent: AccentTheme, onPick: (AccentTheme) -> Unit) {
  Column {
    SettingsSectionTitle("Look")
    Note(SAVED_AS_YOU_GO, Modifier.padding(bottom = 10.dp))
    FlowRow(
      Modifier.selectableGroup().testTag(LookTags.THEMES),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      for (theme in AccentTheme.entries) {
        ChoiceChip(
          text = theme.key,
          selected = theme == accent,
          onClick = { onPick(theme) },
          modifier = Modifier.testTag(LookTags.theme(theme)),
          leading = { Box(Modifier.size(18.dp).background(theme.accent).border(1.dp, WaypointTheme.colors.rule)) },
        )
      }
    }
  }
}
