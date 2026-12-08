package io.github.dl4p1n.waypoint.ui.card

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.alarms.CardIntents
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardPlan
import io.github.dl4p1n.waypoint.core.cards.TransitionAssist
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.data.cards.CardRef
import io.github.dl4p1n.waypoint.ui.session.NextStepAnswer
import io.github.dl4p1n.waypoint.ui.session.SaveSpotDialog
import io.github.dl4p1n.waypoint.ui.session.SessionActivity
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch

/**
 * The whole reminder card, opened by tapping its notification: every button the PC card has, in its order, and Save
 * my spot first under them. Answering closes it. Leaving without an answer leaves the notification up, as the PC's
 * card stays up until it's answered.
 */
class ReminderCardActivity : ComponentActivity() {
  private var card by mutableStateOf<CardRef?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    card = CardIntents.read(intent)
    if (card == null) {
      finish()
      return
    }
    setContent { WaypointTheme { card?.let { ReminderCardRoute(it, onClosed = ::finish) } } }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    CardIntents.read(intent)?.let { card = it }
  }

  companion object {
    fun intent(context: Context, card: CardRef): Intent = CardIntents.put(Intent(context, ReminderCardActivity::class.java), card)
  }
}

@Composable
private fun ReminderCardRoute(card: CardRef, onClosed: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val app = WaypointApp.of(context)
  val scope = rememberCoroutineScope()
  var plan by remember(card) { mutableStateOf<CardPlan?>(null) }
  var saveSpotShown by remember(card) { mutableStateOf(false) }
  var formOpen by remember { mutableStateOf(false) }
  var reply by remember(card) { mutableStateOf<String?>(null) }
  var askingNext by remember(card) { mutableStateOf(false) }
  var project by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }

  LaunchedEffect(card) {
    val found = app.cards.plan(card)
    if (found == null) {
      // Already answered somewhere else, so there's nothing to ask.
      app.notifier.cancel(listOf(card.itemId))
      onClosed()
      return@LaunchedEffect
    }
    plan = found.second
    saveSpotShown = found.second.offersSaveSpot
  }

  Box(Modifier.fillMaxSize().background(WaypointTheme.colors.background)) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.TopCenter) {
      plan?.let { shown ->
        ReminderCard(
          plan = shown,
          saveSpotShown = saveSpotShown,
          reply = reply,
          enabled = !busy,
          onButton = { button ->
            busy = true
            scope.launch {
              if (button == CardButton.Start) {
                // The session card belongs with the rest of the app, not in the card's own task, which ends here.
                context.startActivity(SessionActivity.startFromCardIntent(context, card).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
              } else {
                val said = app.cards.answer(card, button)
                if (said != null) app.notifier.reply(card.itemId, said) else app.notifier.cancel(listOf(card.itemId))
              }
              onClosed()
            }
          },
          onSaveSpot = {
            scope.launch {
              project = app.sessions.activeTaskTitle()
              formOpen = true
            }
          },
          askNext =
            if (askingNext) {
              { next -> app.sessions.setSpotNext(next) }
            } else {
              null
            },
          onNextSaved = { said ->
            reply = said
            askingNext = false
          },
        )
      }
    }
  }

  if (formOpen) {
    SaveSpotDialog(
      project = project,
      save = { form ->
        when (val checked = app.sessions.saveSpot(form)) {
          is SpotCheck.Problem -> checked.text
          is SpotCheck.Ready -> {
            // The card stays up, so Start is still one tap away once the spot is saved.
            reply = SavedSpots.savedReply(checked.project, checked.next)
            askingNext = SavedSpots.asksForNext(checked.next)
            saveSpotShown = false
            formOpen = false
            null
          }
        }
      },
      onDismiss = { formOpen = false },
    )
  }
}

/**
 * The card itself, the PC's ReminderWindow: the kind, the title, when, then its buttons, the first one filled. When a
 * spot was just saved with no next step, [askNext] puts the answer field under the question.
 */
@Composable
fun ReminderCard(
  plan: CardPlan,
  saveSpotShown: Boolean,
  reply: String?,
  onButton: (CardButton) -> Unit,
  onSaveSpot: () -> Unit,
  enabled: Boolean = true,
  askNext: (suspend (String) -> String?)? = null,
  onNextSaved: (String) -> Unit = {},
) {
  FramedCard(Modifier.testTag("reminder_card")) {
    KindLine(plan.kind)
    CardTitle(plan.title)
    DetailLine(plan.detail)
    CardButtons(plan.buttons.map { it.label }, { onButton(plan.buttons[it]) }, enabled)
    if (saveSpotShown) CardLink(TransitionAssist.SAVE_SPOT_LABEL, onSaveSpot, Modifier.padding(top = 4.dp))
    ReplyLine(reply)
    askNext?.let { NextStepAnswer(it, onNextSaved) }
  }
}
