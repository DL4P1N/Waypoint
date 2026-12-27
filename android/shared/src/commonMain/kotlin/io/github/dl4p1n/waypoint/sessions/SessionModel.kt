package io.github.dl4p1n.waypoint.sessions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** The session card: the session going or paused (null: no card), and the line under its action. */
data class SessionUi(val session: Session? = null, val line: String? = null)

/**
 * The session card with no UI in it. It follows the database, so a session started or ended on the PC shows here after
 * a sync, and checks in once when a two-minute trial is up while the app is open. What ending a session says goes to
 * [say], the page's own bar, since the card is gone by then. [clock] is the phone's local time.
 */
class SessionModel(private val store: SessionStore, private val scope: CoroutineScope, private val clock: () -> LocalDateTime, private val say: (String) -> Unit = {}) {
  private val ui = MutableStateFlow(SessionUi())
  val state: StateFlow<SessionUi> = ui.asStateFlow()
  private var checkIn: Job? = null

  init {
    scope.launch { store.changes().collect { refresh() } }
  }

  /** Start now on an item, or Start with a tiny step. [method] says where it was started from, as the PC keeps it. */
  fun start(itemId: Long, tinyStep: Boolean = false, method: String = Activation.TODO_METHOD) = act { store.start(itemId, tinyStep, method) }

  fun didIt() = act { store.didIt() }

  fun smaller() = act { store.smaller() }

  fun pause() = act { store.pause() }

  fun trial() = act { store.trial() }

  fun resume() = act { store.resume() }

  fun end() {
    val id = ui.value.session?.id ?: return
    act { store.end(id) }
  }

  /** Reads the card again: when the app comes back to the front, and after each change. */
  suspend fun refresh() {
    val prompt = store.takeDuePrompt()
    val session = store.current()
    ui.value = SessionUi(session, prompt?.onCard() ?: ui.value.line?.takeIf { session != null && session.id == ui.value.session?.id })
    planCheckIn()
  }

  private fun act(change: suspend () -> SessionReply) {
    scope.launch {
      val reply = change()
      if (reply.session == null) {
        say(reply.text)
        ui.value = SessionUi()
      } else {
        ui.value = SessionUi(reply.session, reply.text)
      }
      planCheckIn()
    }
  }

  /** Waits for the trial's two minutes while the app is open. */
  private suspend fun planCheckIn() {
    checkIn?.cancel()
    val at = store.nextPromptAt() ?: return
    val wait = at.toInstant(TimeZone.UTC) - clock().toInstant(TimeZone.UTC)
    checkIn =
      scope.launch {
        delay(wait.inWholeMilliseconds.coerceAtLeast(0) + 500)
        refresh()
      }
  }
}
