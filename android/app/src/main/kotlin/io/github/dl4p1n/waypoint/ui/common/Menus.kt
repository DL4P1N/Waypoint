package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.ui.theme.PressShape
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/**
 * The PC's ⋯ button. On the phone it's always showing, but quiet: secondary text, with a 4 dp rounded press fill.
 * [description] is what TalkBack says, such as "More for Pay the phone bill".
 */
@Composable
fun MoreButton(onClick: () -> Unit, description: String, modifier: Modifier = Modifier) {
  IconButton(
    onClick = onClick,
    shape = PressShape,
    colors = IconButtonDefaults.iconButtonColors(contentColor = WaypointTheme.colors.secondaryText),
    modifier = modifier,
  ) {
    Icon(painterResource(R.drawable.ic_more_horiz), contentDescription = description, modifier = Modifier.size(20.dp))
  }
}

/** A row's menu, as on the PC: square, the flat surface, a 1 dp rule frame and no shadow. */
@Composable
fun WaypointMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismissRequest,
    shape = RectangleShape,
    containerColor = WaypointTheme.colors.surface,
    tonalElevation = 0.dp,
    shadowElevation = 0.dp,
    border = BorderStroke(1.dp, WaypointTheme.colors.rule),
    modifier = modifier.widthIn(min = 200.dp),
    content = content,
  )
}

/** One entry in a [WaypointMenu], 48 dp tall, in the PC's Regular weight. */
@Composable
fun WaypointMenuItem(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  DropdownMenuItem(
    text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
    onClick = onClick,
    enabled = enabled,
    colors = MenuDefaults.itemColors(textColor = WaypointTheme.colors.text, disabledTextColor = WaypointTheme.colors.quiet),
    contentPadding = PaddingValues(horizontal = 16.dp),
    modifier = modifier.heightIn(min = 48.dp),
  )
}

/** The rule between a menu's parts: doing it, changing it, copying it, and Delete last. */
@Composable
fun WaypointMenuDivider() {
  HorizontalDivider(color = WaypointTheme.colors.rule)
}
