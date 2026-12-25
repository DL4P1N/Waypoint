package io.github.dl4p1n.waypoint.composeapp.bedtime

import io.github.dl4p1n.waypoint.composeapp.ui.UndoMessage
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.BedtimePlan
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.EveningReply
import io.github.dl4p1n.waypoint.evening.EveningSnapshot
import io.github.dl4p1n.waypoint.evening.EveningStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime

/**
 * Tonight's night: its plan, and when the wind-down starts (the first stage), as the Android app's NightAhead, and
 * whether it was skipped.
 */
data class NightAhead(val plan: BedtimePlan, val windDownAt: LocalDateTime?, val skipped: Boolean)

/** What the Bedtime page and Home's Tonight show. [loaded] is false until the first read, so nothing flashes. */
data class BedtimeUi(
  val loaded: Boolean = false,
  val snapshot: EveningSnapshot? = null,
  val night: NightAhead? = null,
  /** What a button did ("Checked off brush teeth."), on the page's bar. */
  val bar: UndoMessage? = null,
) {
  /** Tonight's plan when there's a morning to get up for. */
  val schoolNight: NightAhead? get() = night?.takeIf { it.plan.isSchoolNight }
}

/**
 * The Bedtime page's state and buttons, over the shared [EveningStore], as the Android app's BedtimeSection and
 * TonightCard read and write through its Evening. It reads again whenever the bedtime choices or work hours change,
 * every half minute (so the wind-down's checklist comes and goes on time), and straight after a button. [changed]
 * hears every change, so the phone's notifications are set again (the snooze and Skip tonight live outside the
 * database). Bedtime is gentle: notifications only, nothing locked, and any night can be skipped.
 */
class BedtimeModel(private val store: EveningStore, private val scope: CoroutineScope, private val changed: () -> Unit = {}) {
  private val _state = MutableStateFlow(BedtimeUi())
  val state: StateFlow<BedtimeUi> = _state.asStateFlow()
  private var nextId = 0L

  init {
    scope.launch {
      combine(store.observeChoices(), store.observeReminders(), store.observeWeekly(), store.observeDates(store.now().date)) { _, _, _, _ -> }.collect { reload() }
    }
    scope.launch {
      while (true) {
        delay(30_000)
        reload()
      }
    }
  }

  /** Reads everything again now. */
  fun refresh(): Job = scope.launch { reload() }

  private suspend fun reload() {
    val read =
      runCatching {
          val snapshot = store.snapshot()
          val schedule = store.bedtimeSchedule()
          val now = store.now()
          val plan = schedule.plan(now)
          // Skip tonight marks every stage sent; before bedtime, only a skip can have sent the bedtime stage itself.
          val skipped = store.local.wasSent(plan.morning, BedtimeTask.Bed) && now < plan.bedtime
          val night = NightAhead(plan, schedule.stages(plan).firstOrNull()?.second, skipped)
          snapshot to night
        }
        .getOrNull() ?: return
    _state.update { it.copy(loaded = true, snapshot = read.first, night = read.second) }
  }

  /** Checks a step on tonight's list off, or back on. */
  fun markStep(label: String, done: Boolean) = answer { store.markStep(label, done) }

  /** Not now: the bedtime reminder comes back in a little while, once. */
  fun notNow() = answer { store.snooze() }

  /** Skip tonight: no more bedtime reminders tonight. */
  fun skipTonight() = answer { store.skip() }

  /** Saves the choices and returns why they weren't saved, or null once they are. */
  suspend fun save(choices: BedtimeChoices): String? {
    val problem = store.setChoices(choices)
    if (problem == null) {
      reload()
      changed()
    }
    return problem
  }

  /** The Bedtime reminders switch: every bedtime notification on or off, on the paired devices too. */
  fun setReminders(on: Boolean) {
    scope.launch {
      store.setReminders(on)
      reload()
      changed()
    }
  }

  /** Shows [text] on the bar, such as what Save my spot kept. */
  fun say(text: String) = _state.update { it.copy(bar = UndoMessage(text, action = null, id = ++nextId)) }

  fun closeBar() = _state.update { it.copy(bar = null) }

  private fun answer(change: suspend () -> EveningReply) {
    scope.launch {
      val reply = change()
      reload()
      _state.update { it.copy(bar = UndoMessage(reply.text, action = null, id = ++nextId)) }
      changed()
    }
  }
}
