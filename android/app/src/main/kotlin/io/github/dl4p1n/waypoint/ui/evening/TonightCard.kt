package io.github.dl4p1n.waypoint.ui.evening

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.alarms.EveningNotifier
import io.github.dl4p1n.waypoint.core.cards.CardLabels
import io.github.dl4p1n.waypoint.evening.BedtimeRoutine
import io.github.dl4p1n.waypoint.evening.BedtimeStatus
import io.github.dl4p1n.waypoint.evening.EveningReply
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.session.SaveSpotActivity
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.TodoCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object TonightTags {
  const val CARD = "tonight-card"
  const val SAVE_SPOT = "tonight-save-spot"
  const val NOT_NOW = "tonight-not-now"
  const val SKIP = "tonight-skip"

  fun step(label: String) = "tonight-step-$label"
}

/**
 * Tonight's card on To do, the PC's: only there during the wind-down before an early class or shift, with the
 * routine as check boxes, Save my spot, Not now and Skip tonight. A step is only ever checked here by hand, and
 * nothing is locked. What each button did shows on To do's bar through [say].
 */
@Composable
fun TonightCard(say: (String) -> Unit) {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  val scope = rememberCoroutineScope()
  var status by remember { mutableStateOf<BedtimeStatus?>(null) }
  var round by remember { mutableIntStateOf(0) }
  // Read again every half minute while To do shows, and straight after a button, so the card comes and goes on time.
  LifecycleResumeEffect(Unit) {
    round++
    onPauseOrDispose {}
  }
  LaunchedEffect(round) {
    while (true) {
      status = runCatching { app.evening.tonight() }.getOrNull()
      delay(30_000)
    }
  }
  fun answer(change: suspend () -> EveningReply) {
    scope.launch {
      val reply = change()
      say(reply.text)
      app.alarms.rearm()
      status = app.evening.tonight()
    }
  }
  // The card fades and lifts in when the wind-down starts, and folds away once it's done with.
  AppearWith(status) { shown ->
    TonightCardContent(
      shown,
      onStep = { label, done -> answer { app.evening.markStep(label, done) } },
      onSaveSpot = { context.startActivity(SaveSpotActivity.intent(context)) },
      onNotNow = { answer { app.evening.snooze() } },
      onSkip = { answer { app.evening.skip() } },
    )
  }
}

@Composable
fun TonightCardContent(status: BedtimeStatus, onStep: (String, Boolean) -> Unit, onSaveSpot: () -> Unit, onNotNow: () -> Unit, onSkip: () -> Unit) {
  val colors = WaypointTheme.colors
  TodoCard(Modifier.testTag(TonightTags.CARD)) {
    Column(Modifier.padding(top = 11.dp, bottom = 11.dp, end = 10.dp)) {
      Text(BedtimeRoutine.label(status.plan), style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(bottom = 4.dp))
      for (step in status.steps) {
        CheckRow(step.label, step.done, { onStep(step.label, it) }, Modifier.testTag(TonightTags.step(step.label)))
      }
      FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SecondaryButton(CardLabels.SAVE_SPOT, onSaveSpot, Modifier.testTag(TonightTags.SAVE_SPOT), quiet = true)
        SecondaryButton(CardLabels.NOT_NOW, onNotNow, Modifier.testTag(TonightTags.NOT_NOW), quiet = true)
        SecondaryButton(EveningNotifier.SKIP_TONIGHT, onSkip, Modifier.testTag(TonightTags.SKIP), quiet = true)
      }
    }
  }
}
