package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * What opens over a page: a menu sheet at the bottom and a form in the middle, each over the dimmed page (a tap on
 * it closes them), and the PC's choice chip that forms and filters use. Drawn as To do's row menu and Rename are.
 */

/** Keeps a tap on a sheet from reaching the scrim behind it, which closes the sheet. */
@Composable
fun Modifier.keepTaps(): Modifier = clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})

/** A row's menu: a sheet at the bottom with the row's [title] in quiet words over its lines. */
@Composable
fun MenuSheet(title: String, onClose: () -> Unit, lines: @Composable ColumnScope.() -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).keepTaps().padding(vertical = 8.dp)) {
      Words(title, WaypointTheme.type.bodyMedium, Modifier.padding(horizontal = PageMargins.Start, vertical = 10.dp), color = colors.secondaryText, maxLines = 2)
      lines()
      Spacer(Modifier.height(8.dp))
    }
  }
}

/** A short rule between a menu's parts (Delete is set apart from the rest). */
@Composable
fun MenuRule() {
  Rule(Modifier.padding(vertical = 4.dp))
}

/** A form in the middle of the screen: its [title] in the Light headline size, then its fields, scrolling when tall. */
@Composable
fun FormBox(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
    Column(
      Modifier.padding(horizontal = 24.dp, vertical = 24.dp)
        .fillMaxWidth()
        .background(colors.surface)
        .border(1.dp, colors.rule)
        .keepTaps()
        .verticalScroll(rememberScrollState())
        .padding(20.dp),
    ) {
      Words(title, WaypointTheme.type.headline)
      content()
    }
  }
}

/** A form's Cancel and its main button, on the right. */
@Composable
fun FormButtons(confirm: String, onConfirm: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
  Row(modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
    FlatButton("Cancel", onCancel)
    FlatButton(confirm, onConfirm, main = true)
  }
}

/** A form field's label, in secondary words over it. */
@Composable
fun FieldLabel(text: String) {
  Words(text, WaypointTheme.type.labelLarge, Modifier.padding(top = 14.dp, bottom = 6.dp), color = WaypointTheme.colors.secondaryText)
}

/**
 * The PC's choice: a 1 dp rule frame around its words. Picked, it has the surface fill, an accent frame and
 * SemiBold, as the Android app's filters and History's views.
 */
@Composable
fun ChoiceChip(text: String, picked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Box(
    modifier
      .heightIn(min = 36.dp)
      .focusOutline()
      .background(if (picked) colors.surfaceHover else colors.background)
      .border(1.dp, if (picked) colors.accent else colors.rule)
      .selectable(selected = picked, role = Role.RadioButton, onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 6.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(
      text,
      WaypointTheme.type.labelLarge.copy(fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal),
      color = if (picked) colors.text else colors.secondaryText,
      maxLines = 1,
    )
  }
}
