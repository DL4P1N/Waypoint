package io.github.dl4p1n.waypoint.ui.card

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.cards.AfterThis
import io.github.dl4p1n.waypoint.core.cards.CardLabels
import io.github.dl4p1n.waypoint.ui.session.Sessions

/** "Earlier you meant to: ..." with Start and Not now, the PC's AfterThisCard. */
@Composable
fun AfterThisCard(title: String, onStart: () -> Unit, onNotNow: () -> Unit, modifier: Modifier = Modifier) {
  BarCard(modifier.testTag("after_this")) {
    Text(AfterThis.line(title), style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text)
    ButtonRow(Modifier.padding(top = 0.dp)) {
      SecondaryButton(CardLabels.START, onStart)
      SecondaryButton(CardLabels.NOT_NOW, onNotNow)
    }
  }
}

/**
 * For the top of To do: takes the one item held for "after this", if there is one, and shows it once. Taking it is
 * what drops the hold, so whatever's chosen, it doesn't come back. Start opens a session on it.
 */
@Composable
fun HeldForAfterThis(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  var held by rememberSaveable { mutableStateOf<Pair<Long, String>?>(null) }
  var taken by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (!taken) {
      taken = true
      held = app.cards.takeAfterThis()?.let { it.id to it.title }
    }
  }
  AppearWith(held) { (id, title) ->
    AfterThisCard(
      title,
      onStart = {
        held = null
        Sessions.start(context, id)
      },
      onNotNow = { held = null },
      modifier = modifier,
    )
  }
}
