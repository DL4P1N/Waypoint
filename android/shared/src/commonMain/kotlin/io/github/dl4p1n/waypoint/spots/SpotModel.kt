package io.github.dl4p1n.waypoint.spots

import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Save my spot's form. [question] is set once a spot saved with no next step asks for one, and [next] is the answer. */
data class SpotUi(
  val open: Boolean = false,
  val form: SpotForm = BLANK,
  val problem: String? = null,
  val question: String? = null,
  val next: String = "",
  val saving: Boolean = false,
) {
  companion object {
    val BLANK = SpotForm("", "", "", "", "")
  }
}

/**
 * The Save my spot form with no UI in it, as the Android app's SaveSpotActivity: it opens with the task being worked
 * on as the project, says what's missing, and once saved with no next step asks for one. What's typed stays while the
 * app runs, until it's saved or closed. [saved] runs after each spot kept, since tonight's list has a step for it.
 */
class SpotModel(private val store: SpotStore, private val scope: CoroutineScope, private val saved: () -> Unit = {}) {
  private val ui = MutableStateFlow(SpotUi())
  val state: StateFlow<SpotUi> = ui.asStateFlow()

  /** What was saved so far, newest first, for Notes. */
  fun observeRows(): Flow<List<SavedSpotRow>> = store.observeRows()

  /** Shows what was saved, on the bar of the page the form was opened from. */
  private var say: (String) -> Unit = {}

  /** Opens a new form; one that's already open stays as it is. [say] hears what was saved. */
  fun open(say: (String) -> Unit) {
    if (ui.value.open) return
    this.say = say
    ui.value = SpotUi(open = true)
    scope.launch {
      val project = store.workingOn() ?: return@launch
      ui.update { if (it.open && it.form.project.isEmpty()) it.copy(form = it.form.copy(project = project)) else it }
    }
  }

  fun edit(form: SpotForm) = ui.update { it.copy(form = form, problem = null) }

  fun editNext(next: String) = ui.update { it.copy(next = next) }

  fun save() = saving {
    when (val checked = store.save(ui.value.form)) {
      is SpotCheck.Problem -> { form -> form.copy(problem = checked.text) }
      is SpotCheck.Ready -> {
        saved()
        val reply = SavedSpots.savedReply(checked.project, checked.next)
        if (SavedSpots.asksForNext(checked.next)) { form -> form.copy(question = reply) } else finish(reply)
      }
    }
  }

  /** Save under the question: the next step goes on the spot that asked. */
  fun saveNext() {
    if (ui.value.next.isBlank()) return
    saving { finish(store.setNext(ui.value.next) ?: SavedSpots.NOT_WAITING) }
  }

  /** Back, or Not now under the question. What was typed is forgotten; a spot already saved stays saved. */
  fun close() = ui.update { it.copy(open = false) }

  private fun finish(reply: String): (SpotUi) -> SpotUi {
    say(reply)
    return { it.copy(open = false) }
  }

  /**
   * One save at a time, so a second tap never keeps the spot twice. What [block] makes of the form shows in the same
   * step as saving ends, so a tap on what it shows always counts.
   */
  private fun saving(block: suspend () -> (SpotUi) -> SpotUi) {
    if (ui.value.saving || !ui.value.open) return
    ui.update { it.copy(saving = true) }
    scope.launch {
      var after: (SpotUi) -> SpotUi = { it }
      try {
        after = block()
      } finally {
        ui.update { after(it).copy(saving = false) }
      }
    }
  }
}
