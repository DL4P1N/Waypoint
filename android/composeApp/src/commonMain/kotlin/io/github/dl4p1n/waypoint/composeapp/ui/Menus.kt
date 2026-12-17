package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * A row's or a page's ⋯ menu. On Android it drops down from the ⋯ (WaypointMenu); on the iPhone it's an action sheet
 * at the bottom of the page, as To do's and Notes' menus are: a heading in secondary words, one 52 dp line per
 * choice, rules between the menu's parts (doing it, changing it, copying it, and Delete last), and Cancel at the end.
 * Open it from [RowMore] or [MoreSquare] (Parts.kt).
 */

/**
 * One line of a menu. [startsGroup] draws a rule over it, the start of a new part of the menu. [danger] words are
 * red (Delete). A line that isn't [enabled] is quiet and does nothing.
 */
data class MenuOption(
  val text: String,
  val onClick: () -> Unit,
  val danger: Boolean = false,
  val enabled: Boolean = true,
  val startsGroup: Boolean = false,
)

/**
 * The menu for [value] (the row it's for), while it isn't null: [heading] and [options] are worked out from it.
 * Picking a line closes the menu and then does it.
 */
@Composable
fun <T : Any> BoxScope.ActionMenu(
  value: T?,
  onClose: () -> Unit,
  heading: (T) -> String?,
  options: (T) -> List<MenuOption>,
  cancel: String = "Cancel",
) {
  BottomSheet(value, onClose, heading = heading) { shown ->
    // A line that opens more choices in the menu's place (What is this? ›) crossfades to them.
    Changing(shown) { asked ->
      Column {
        options(asked).forEach { option ->
          if (option.startsGroup) Rule()
          MenuOptionLine(option) {
            onClose()
            option.onClick()
          }
        }
      }
    }
    Rule()
    MenuOptionLine(MenuOption(cancel, onClose)) { onClose() }
    Spacer(Modifier.height(4.dp))
  }
}

/** [ActionMenu] while [open]. */
@Composable
fun BoxScope.ActionMenu(open: Boolean, onClose: () -> Unit, heading: String?, options: List<MenuOption>, cancel: String = "Cancel") {
  ActionMenu(if (open) Unit else null, onClose, heading = { _: Unit -> heading }, options = { _: Unit -> options }, cancel = cancel)
}

/** One line of a menu: its words, the whole row one 52 dp target. */
@Composable
fun MenuOptionLine(option: MenuOption, onClick: () -> Unit = option.onClick) {
  val colors = WaypointTheme.colors
  Row(
    Modifier.fillMaxWidth()
      .heightIn(min = 52.dp)
      .focusOutline()
      .clickable(enabled = option.enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = PageMargins.Start),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(
      option.text,
      WaypointTheme.type.bodyLarge,
      color =
        when {
          !option.enabled -> colors.quiet
          option.danger -> colors.urgent
          else -> colors.text
        },
    )
  }
}
