package io.github.dl4p1n.waypoint.composeapp.sessions

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.sessions.Activation
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.sessions.SessionStatus

/**
 * The session card, as the Android app's: the task, the one thing to do right now, what the last button said, and the
 * buttons (Did it, Make it smaller, Pause, End, and Try 2 minutes once something's been done). A paused one offers
 * Pick up where I left off and End. Nothing shows when no session is going or paused.
 */
@Composable
fun SessionCard(model: SessionModel) {
  val state by model.state.collectAsState()
  val links = LocalUriHandler.current
  Appearing(state.session) { session ->
    val paused = session.status == SessionStatus.Paused
    Column(Modifier.fillMaxWidth().animateContentSize(Motion.calm(Motion.MEDIUM))) {
      GroupHeading(if (paused) "Paused" else "Right now")
      Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Words(session.taskTitle, WaypointTheme.type.labelMedium, color = WaypointTheme.colors.secondaryText, maxLines = 2)
        Words(session.action, WaypointTheme.type.titleLarge)
        state.line?.let { Words(it, WaypointTheme.type.bodyMedium, color = WaypointTheme.colors.secondaryText) }
      }
      FlowRow(
        Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (paused) {
          OutlinedButton(Activation.PICK_UP, model::resume, small = true)
        } else {
          OutlinedButton(Activation.DID_IT, model::didIt, small = true)
          OutlinedButton(Activation.SMALLER, model::smaller, small = true)
          if (session.canTrial) OutlinedButton(Activation.TRIAL, model::trial, small = true)
          OutlinedButton(Activation.PAUSE, model::pause, small = true)
        }
        OutlinedButton(Activation.END, model::end, small = true)
        // Web pages only (SafeResource), so nothing here can run anything.
        session.resource?.let { link -> OutlinedButton(Activation.OPEN_THE_WORK, { runCatching { links.openUri(link) } }, small = true) }
      }
    }
  }
}
