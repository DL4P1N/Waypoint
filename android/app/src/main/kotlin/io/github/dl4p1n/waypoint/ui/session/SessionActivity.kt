package io.github.dl4p1n.waypoint.ui.session

import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.backOpensApp
import io.github.dl4p1n.waypoint.freshStart
import io.github.dl4p1n.waypoint.ui.common.CalmChange
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.background
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.alarms.CardIntents
import io.github.dl4p1n.waypoint.core.cards.CardLabels
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.SafeResource
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.onCard
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.data.cards.CardRef
import io.github.dl4p1n.waypoint.data.session.SessionReply
import io.github.dl4p1n.waypoint.ui.card.AfterThisCard
import io.github.dl4p1n.waypoint.ui.card.BarCard
import io.github.dl4p1n.waypoint.ui.card.ButtonRow
import io.github.dl4p1n.waypoint.ui.card.ReplyLine
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.theme.applyBackground
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Ways into a Start session from anywhere in the app. The To do row menu calls [start] for "Start now" and
 * "Start with a tiny step", and a paused row's "Pick up where I left off" calls [start] too, which picks it up.
 */
object Sessions {
  /**
   * Starts on an item and opens the session card. With [tinyStep], it goes one smaller straight away. [method] says
   * where it was started from, as on the PC: the row's menu, the suggestion, or an energy button.
   */
  fun start(context: Context, itemId: Long, tinyStep: Boolean = false, method: String = Activation.TODO_METHOD) =
    context.startActivity(SessionActivity.startIntent(context, itemId, tinyStep, method))

  /** Opens the session card on whatever is going or paused. */
  fun open(context: Context) = context.startActivity(SessionActivity.openIntent(context))

  /** Opens the Save my spot form. */
  fun saveSpot(context: Context) = context.startActivity(SaveSpotActivity.intent(context))
}

/** What the session screen shows. */
data class SessionScreenState(
  val loaded: Boolean = false,
  val session: Session? = null,
  val reply: String? = null,
  val afterThis: Pair<Long, String>? = null,
  val busy: Boolean = false,
)

class SessionViewModel(private val app: WaypointApp) : ViewModel() {
  var state by mutableStateOf(SessionScreenState())
    private set

  private var handled: Intent? = null

  /** Does what the screen was opened for, once per intent. */
  fun handle(intent: Intent) {
    if (handled === intent) return
    handled = intent
    when (intent.action) {
      SessionActivity.ACTION_START ->
        act {
          app.sessions.start(
            intent.getLongExtra(SessionActivity.EXTRA_ITEM, -1),
            intent.getBooleanExtra(SessionActivity.EXTRA_TINY, false),
            intent.getStringExtra(SessionActivity.EXTRA_METHOD) ?: Activation.TODO_METHOD,
          )
        }
      SessionActivity.ACTION_START_FROM_CARD -> {
        val card = CardIntents.read(intent) ?: return refresh()
        act {
          app.notifier.cancel(listOf(card.itemId))
          app.cards.start(card)
        }
      }
      else -> refresh()
    }
  }

  fun refresh() {
    viewModelScope.launch {
      // While no notification can show, the card says "Two minutes are up." itself.
      val checkIn = app.checkIn.forCard()
      state = state.copy(loaded = true, session = app.sessions.current(), reply = checkIn?.onCard() ?: state.reply)
    }
  }

  fun didIt() = act(bringBackHeld = true) { app.sessions.didIt() }

  fun smaller() = act { app.sessions.smaller() }

  /** Pause and Pick up take down a check-in that's still showing, as on the iPhone: it asked about a session going on. */
  fun pause() = withoutCheckIn { app.sessions.pause() }

  fun trial() = act { app.sessions.trial() }

  fun pickUp() = withoutCheckIn { app.sessions.resume() }

  fun end() {
    val id = state.session?.id ?: return
    act { app.sessions.end(id) }
  }

  private fun withoutCheckIn(change: suspend () -> SessionReply) {
    val id = state.session?.id
    act { change().also { id?.let(app.notifier::cancelSessionPrompt) } }
  }

  fun startHeld() {
    val (id, _) = state.afterThis ?: return
    state = state.copy(afterThis = null)
    act { app.sessions.start(id) }
  }

  fun notNowHeld() {
    state = state.copy(afterThis = null)
  }

  /** Did it that ends the session is a natural point to bring back something put off earlier, as on the PC. */
  private fun act(bringBackHeld: Boolean = false, change: suspend () -> SessionReply) {
    if (state.busy) return
    state = state.copy(busy = true)
    viewModelScope.launch {
      try {
        val reply = change()
        val shown = reply.session ?: app.sessions.current()
        val held = if (bringBackHeld && reply.session == null) app.cards.takeAfterThis()?.let { it.id to it.title } else state.afterThis
        state = state.copy(loaded = true, session = shown, reply = reply.text, afterThis = held)
      } finally {
        state = state.copy(busy = false)
      }
    }
  }
}

/** The session card on its own screen, the PC's SessionCard in Ask. */
class SessionActivity : ComponentActivity() {
  private val model: SessionViewModel by viewModels {
    object : androidx.lifecycle.ViewModelProvider.Factory {
      @Suppress("UNCHECKED_CAST")
      override fun <T : ViewModel> create(modelClass: Class<T>): T = SessionViewModel(WaypointApp.of(this@SessionActivity)) as T
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyBackground(WaypointApp.of(this).look.background.value)
    // Reopened from Recents, it only shows how things are: Start was already done when it was tapped.
    if (freshStart(savedInstanceState != null, intent.flags)) model.handle(intent) else model.refresh()
    setContent {
      WaypointTheme(WaypointApp.of(this).look) {
        LaunchedEffect(Unit) {
          // The two-minute check-in can change the card while it's open.
          while (true) {
            delay(REFRESH_MILLIS)
            if (!model.state.busy) model.refresh()
          }
        }
        BackHandler { leave() }
        SessionScreen(
          state = model.state,
          onBack = ::leave,
          onDidIt = model::didIt,
          onSmaller = model::smaller,
          onPause = model::pause,
          onEnd = model::end,
          onTrial = model::trial,
          onPickUp = model::pickUp,
          onOpenWork = { link -> openWork(link) },
          onStartHeld = model::startHeld,
          onNotNowHeld = model::notNowHeld,
        )
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    model.handle(intent)
  }

  /**
   * Back, by the arrow or the phone's own. Opened by a notification with Waypoint closed, there's no page under the
   * card to go back to, so the app opens where it always does instead of the phone's home screen.
   */
  private fun leave() {
    if (backOpensApp(isTaskRoot)) startActivity(Intent(this, MainActivity::class.java))
    finish()
  }

  private fun openWork(link: String) {
    try {
      startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
    } catch (_: ActivityNotFoundException) {
      // Nothing on the phone opens web links. The link is still in the saved spot.
    }
  }

  companion object {
    const val ACTION_START = "io.github.dl4p1n.waypoint.action.START_SESSION"
    const val ACTION_START_FROM_CARD = "io.github.dl4p1n.waypoint.action.START_FROM_CARD"
    const val EXTRA_ITEM = "session_item_id"
    const val EXTRA_TINY = "tiny_step"
    const val EXTRA_METHOD = "session_method"
    private const val REFRESH_MILLIS = 15_000L

    fun startIntent(context: Context, itemId: Long, tinyStep: Boolean, method: String = Activation.TODO_METHOD): Intent =
      Intent(context, SessionActivity::class.java)
        .setAction(ACTION_START)
        .putExtra(EXTRA_ITEM, itemId)
        .putExtra(EXTRA_TINY, tinyStep)
        .putExtra(EXTRA_METHOD, method)

    fun startFromCardIntent(context: Context, card: CardRef): Intent =
      CardIntents.put(Intent(context, SessionActivity::class.java).setAction(ACTION_START_FROM_CARD), card)

    fun openIntent(context: Context): Intent = Intent(context, SessionActivity::class.java)
  }
}

@Composable
fun SessionScreen(
  state: SessionScreenState,
  onBack: () -> Unit,
  onDidIt: () -> Unit,
  onSmaller: () -> Unit,
  onPause: () -> Unit,
  onEnd: () -> Unit,
  onTrial: () -> Unit,
  onPickUp: () -> Unit,
  onOpenWork: (String) -> Unit,
  onStartHeld: () -> Unit,
  onNotNowHeld: () -> Unit,
) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(start = 8.dp, end = PageMargins.End)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text)) {
          Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
        }
      }
      Column(Modifier.padding(start = PageMargins.Start - 8.dp)) {
        val session = state.session
        when {
          session != null ->
            SessionCard(session, enabled = !state.busy, onDidIt, onSmaller, onPause, onEnd, onTrial, onPickUp, onOpenWork)
          state.loaded && state.reply == null ->
            Text(Activation.NOTHING_IN_PROGRESS, style = MaterialTheme.typography.bodyLarge, color = colors.secondaryText)
        }
        ReplyLine(state.reply, Modifier.testTag("session_reply"))
        state.afterThis?.let { (_, title) -> AfterThisCard(title, onStartHeld, onNotNowHeld, Modifier.padding(top = 14.dp)) }
      }
    }
  }
}

/**
 * The task in small type, the one thing to do now, then Did it, Make it smaller, Pause, End, and Try 2 minutes once
 * something's been done. Open the work shows when a saved spot left a link. A paused session offers to pick it up.
 */
@Composable
fun SessionCard(
  session: Session,
  enabled: Boolean,
  onDidIt: () -> Unit,
  onSmaller: () -> Unit,
  onPause: () -> Unit,
  onEnd: () -> Unit,
  onTrial: () -> Unit,
  onPickUp: () -> Unit,
  onOpenWork: (String) -> Unit,
) {
  BarCard(Modifier.testTag("session_card")) {
    Text(session.taskTitle, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText, maxLines = 1)
    // The next step fades up in place of the one just done.
    CalmChange(session.action) { action ->
      Text(
        action,
        modifier = Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 6.dp),
        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp),
        color = WaypointTheme.colors.text,
      )
    }
    ButtonRow(Modifier.padding(top = 0.dp)) {
      if (session.status == SessionStatus.Paused) {
        SecondaryButton(Activation.PICK_UP, onPickUp, enabled = enabled)
        SecondaryButton(CardLabels.END, onEnd, enabled = enabled)
      } else {
        SecondaryButton(CardLabels.DID_IT, onDidIt, enabled = enabled)
        SecondaryButton(CardLabels.SMALLER, onSmaller, enabled = enabled)
        SecondaryButton(CardLabels.PAUSE, onPause, enabled = enabled)
        SecondaryButton(CardLabels.END, onEnd, enabled = enabled)
        if (session.canTrial) SecondaryButton(CardLabels.TRIAL, onTrial, enabled = enabled)
      }
      SafeResource.check(session.resource)?.let { link -> SecondaryButton(OPEN_THE_WORK, { onOpenWork(link) }, enabled = enabled) }
    }
  }
}

const val OPEN_THE_WORK = "Open the work"
