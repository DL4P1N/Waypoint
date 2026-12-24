package io.github.dl4p1n.waypoint.ui.card

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import io.github.dl4p1n.waypoint.core.Feedback
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardPlan
import io.github.dl4p1n.waypoint.core.cards.TransitionAssist
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.data.cards.CardRef
import io.github.dl4p1n.waypoint.ui.session.NextStepAnswer
import io.github.dl4p1n.waypoint.ui.session.SaveSpotDialog
import io.github.dl4p1n.waypoint.ui.feedback.FeedbackLine
import io.github.dl4p1n.waypoint.ui.session.SessionActivity
import io.github.dl4p1n.waypoint.ui.waiting.copyFollowUp
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.theme.applyBackground
import kotlinx.coroutines.launch

/**
 * The whole reminder card, opened by tapping its notification: every button the PC card has, in its order, and Save
 * my spot first under them. Answering closes it. Leaving without an answer leaves the notification up, as the PC's
 * card stays up until it's answered.
 */
class ReminderCardActivity : ComponentActivity() {
  private var card by mutableStateOf<CardRef?>(null)

  /** A button pressed on the notification that needs the card to finish it, such as Follow up, which opens the mail app. */
  private var pressed by mutableStateOf<CardButton?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyBackground(WaypointApp.of(this).look.background.value)
    card = CardIntents.read(intent)
    pressed = pressedIn(intent).takeIf { savedInstanceState == null }
    if (card == null) {
      finish()
      return
    }
    setContent { WaypointTheme(WaypointApp.of(this).look) { card?.let { ReminderCardRoute(it, pressed, onClosed = ::finish) } } }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    CardIntents.read(intent)?.let { card = it }
    pressed = pressedIn(intent)
  }

  companion object {
    private const val PRESSED = "pressed"

    fun intent(context: Context, card: CardRef, answer: CardButton? = null): Intent =
      CardIntents.put(Intent(context, ReminderCardActivity::class.java), card).apply { answer?.let { putExtra(PRESSED, it.name) } }

    private fun pressedIn(intent: Intent): CardButton? = intent.getStringExtra(PRESSED)?.let { name -> CardButton.entries.firstOrNull { it.name == name } }
  }
}

@Composable
private fun ReminderCardRoute(card: CardRef, pressed: CardButton?, onClosed: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val app = WaypointApp.of(context)
  val scope = rememberCoroutineScope()
  var plan by remember(card) { mutableStateOf<CardPlan?>(null) }
  var saveSpotShown by remember(card) { mutableStateOf(false) }
  var formOpen by rememberSaveable { mutableStateOf(false) }
  var reply by remember(card) { mutableStateOf<String?>(null) }
  var askingNext by remember(card) { mutableStateOf(false) }
  var project by rememberSaveable { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }

  /** Every button but Start: answered here, then the card closes. Follow up also copies the draft and opens the mail app. */
  suspend fun answer(button: CardButton) {
    val waiting = if (button == CardButton.FollowUp) app.cards.waitingFor(card.itemId) else null
    val said = app.cards.answer(card, button)
    waiting?.let { copyFollowUp(context, it) }
    if (said != null) app.notifier.reply(card.itemId, said) else app.notifier.cancel(listOf(card.itemId))
  }

  LaunchedEffect(card) {
    val found = app.cards.plan(card)
    if (found == null) {
      // Already answered somewhere else, so there's nothing to ask.
      app.notifier.cancel(listOf(card.itemId))
      onClosed()
      return@LaunchedEffect
    }
    if (pressed != null && pressed in found.second.buttons && pressed != CardButton.Start) {
      answer(pressed)
      onClosed()
      return@LaunchedEffect
    }
    plan = found.second
    saveSpotShown = found.second.offersSaveSpot
  }

  Box(Modifier.fillMaxSize().background(WaypointTheme.colors.background)) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), contentAlignment = Alignment.TopCenter) {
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
                answer(button)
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
          feedback = {
            FeedbackLine(
              keep = {
                app.cards.didntHelp(card.itemId)
                app.feedback.add(Feedback.REMINDER, card.itemId)
              },
              note = { id, line -> app.feedback.note(id, line) },
            )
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
  feedback: @Composable () -> Unit = {},
) {
  // The card fades up from 98% of its size as it opens, like any window.
  FramedCard(Modifier.dialogIn().testTag("reminder_card")) {
    KindLine(plan.kind)
    CardTitle(plan.title)
    DetailLine(plan.detail)
    CardButtons(plan.buttons.map { it.label }, { onButton(plan.buttons[it]) }, enabled)
    Appear(saveSpotShown) { CardLink(TransitionAssist.SAVE_SPOT_LABEL, onSaveSpot, Modifier.padding(top = 4.dp)) }
    ReplyLine(reply)
    AppearWith(askNext) { NextStepAnswer(it, onNextSaved) }
    // Small and last, apart from the card's own buttons, so it's never mistaken for one of them.
    feedback()
  }
}
