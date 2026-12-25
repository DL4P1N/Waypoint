package io.github.dl4p1n.waypoint.composeapp.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.LookChoice
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.look.Accent
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.TextSize

/**
 * Settings, Look, as on Android: the backgrounds (Black, Graphite, Midnight, Light, Sepia), each with its page colour
 * as the swatch, then the PC's accents, each with its swatch in the picked background's shade, then the text size on
 * this phone. A pick changes the whole app at once and is saved straight away.
 */
@Composable
internal fun LookSection(look: LookChoice) {
  val background by look.background.collectAsState()
  val accent by look.accent.collectAsState()
  val textSize by look.textSize.collectAsState()
  val colors = WaypointTheme.colors
  val rowModifier = Modifier.padding(start = PageMargins.Start, end = PageMargins.End)
  GroupHeading("Look")
  Note(SettingsWords.SAVED_AS_YOU_GO, rowModifier.padding(bottom = 10.dp))
  FlowRow(
    rowModifier.selectableGroup().padding(bottom = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    for (page in Backgrounds.all) {
      ChoiceChip(
        text = page.label,
        selected = page == background,
        onClick = { look.setBackground(page) },
        leading = { Box(Modifier.size(18.dp).background(Color(page.background)).border(1.dp, colors.inputBorder)) },
      )
    }
  }
  FlowRow(
    rowModifier.selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    for (choice in Accent.entries) {
      ChoiceChip(
        text = choice.key,
        selected = choice == accent,
        onClick = { look.setAccent(choice) },
        leading = { Box(Modifier.size(18.dp).background(Color(background.accent(choice))).border(1.dp, colors.rule)) },
      )
    }
  }
  FieldLabel(TextSize.LABEL, rowModifier)
  FlowRow(
    rowModifier.selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    for (size in TextSize.entries) ChoiceChip(text = size.label, selected = size == textSize, onClick = { look.setTextSize(size) })
  }
}
