package io.github.dl4p1n.waypoint.ui.session

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.listSaver
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.ui.common.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.cards.CardLabels
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.theme.applyBackground
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import kotlinx.coroutines.launch

/** Test tags for Save my spot's answer field, which follows a spot saved with no next step. */
object SaveSpotTags {
  const val NEXT_ANSWER = "next_answer"
}

/** What's typed so far, kept when Android ends the app while the form is open. */
private val SpotFormSaver =
  listSaver<SpotForm, String>(
    save = { listOf(it.project, it.stopped, it.next, it.links, it.thoughts) },
    restore = { SpotForm(it[0], it[1], it[2], it[3], it[4]) },
  )

/**
 * The Save my spot form, the PC's SaveSpotWindow: project, where it stopped, the next step, links and loose thoughts.
 * [save] returns the problem to show, or null once it's saved. [draft] fills it in with what was typed before it was
 * closed from outside, and [onTyped] hears each change.
 */
@Composable
fun SaveSpotForm(
  project: String?,
  save: suspend (SpotForm) -> String?,
  onCancel: () -> Unit,
  modifier: Modifier = Modifier,
  draft: SpotForm? = null,
  onTyped: (SpotForm) -> Unit = {},
) {
  var form by rememberSaveable(stateSaver = SpotFormSaver) { mutableStateOf(draft ?: SpotForm(project.orEmpty(), "", "", "", "")) }
  var problem by rememberSaveable { mutableStateOf<String?>(null) }
  var saving by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  fun type(typed: SpotForm) {
    form = typed
    onTyped(typed)
  }

  Column(modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
    FormTitle(SavedSpots.TITLE)
    SpotField(SavedSpots.PROJECT, form.project, SavedSpots.PROJECT_HINT) { type(form.copy(project = it)) }
    SpotField(SavedSpots.STOPPED, form.stopped, SavedSpots.STOPPED_HINT) { type(form.copy(stopped = it)) }
    SpotField(SavedSpots.NEXT, form.next, SavedSpots.NEXT_HINT) { type(form.copy(next = it)) }
    SpotField(SavedSpots.LINKS, form.links, null, lines = true) { type(form.copy(links = it)) }
    SpotField(SavedSpots.THOUGHTS, form.thoughts, null, lines = true) { type(form.copy(thoughts = it)) }
    AppearWith(problem) { ProblemLine(it) }
    ButtonPair(
      confirm = SavedSpots.SAVE,
      onConfirm = {
        saving = true
        scope.launch {
          try {
            problem = save(form)
          } finally {
            saving = false
          }
        }
      },
      dismiss = SavedSpots.CANCEL,
      onDismiss = onCancel,
      confirmEnabled = !saving,
      modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
    )
  }
}

/**
 * The answer to "What's the next thing to do when you come back?", which saving a spot with no next step asks, as on
 * the PC: one Next step field and Save. [save] returns what to say, or null when the spot isn't waiting anymore.
 * [onDismiss], when given, adds Not now beside Save, for a screen that has nothing else to leave by.
 */
@Composable
fun NextStepAnswer(save: suspend (String) -> String?, onSaved: (String) -> Unit, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
  var next by rememberSaveable { mutableStateOf("") }
  var saving by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val onSave: () -> Unit = {
    saving = true
    scope.launch {
      try {
        onSaved(save(next) ?: SavedSpots.NOT_WAITING)
      } finally {
        saving = false
      }
    }
  }

  Column(modifier.fillMaxWidth()) {
    SpotField(SavedSpots.NEXT, next, SavedSpots.NEXT_HINT, tag = SaveSpotTags.NEXT_ANSWER) { next = it }
    if (onDismiss != null) {
      ButtonPair(
        confirm = SavedSpots.SAVE,
        onConfirm = onSave,
        dismiss = CardLabels.NOT_NOW,
        onDismiss = onDismiss,
        confirmEnabled = !saving && next.isNotBlank(),
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
      )
    } else {
      SecondaryButton(SavedSpots.SAVE, onSave, Modifier.padding(top = 10.dp), enabled = !saving && next.isNotBlank())
    }
  }
}

@Composable
private fun FormTitle(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, fontWeight = FontWeight.Light),
    color = WaypointTheme.colors.text,
  )
}

@Composable
private fun ProblemLine(text: String) {
  Text(
    text,
    modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.bodyMedium,
    color = WaypointTheme.colors.secondaryText,
  )
}

/** A labelled field, as the PC's FieldBox: the label over it in secondary text, a surface fill and a rule frame. */
@Composable
private fun SpotField(label: String, value: String, hint: String?, lines: Boolean = false, tag: String = label, onChange: (String) -> Unit) {
  val colors = WaypointTheme.colors
  Text(label, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp), style = MaterialTheme.typography.labelMedium, color = colors.secondaryText)
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = Modifier.fillMaxWidth().heightIn(min = if (lines) 72.dp else 0.dp).testTag(tag),
    placeholder = hint?.let { { Text(it, color = colors.quiet) } },
    singleLine = !lines,
    minLines = if (lines) 2 else 1,
    shape = RectangleShape,
    textStyle = MaterialTheme.typography.bodyLarge,
    colors =
      OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.text,
        unfocusedTextColor = colors.text,
        unfocusedBorderColor = colors.rule,
        focusedBorderColor = colors.accent,
        focusedContainerColor = colors.surface,
        unfocusedContainerColor = colors.surface,
        cursorColor = colors.accent,
      ),
  )
}

/** Save my spot over another screen, such as the reminder card, which stays up behind it. */
@Composable
fun SaveSpotDialog(project: String?, save: suspend (SpotForm) -> String?, onDismiss: () -> Unit) {
  val colors = WaypointTheme.colors
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    SaveSpotForm(
      project,
      save,
      onDismiss,
      Modifier.dialogIn().fillMaxWidth().padding(16.dp).imePadding().background(colors.background).border(1.dp, colors.rule),
    )
  }
}

/**
 * The form on its own screen, for a Save my spot button anywhere. What it says once saved shows on To do's bar. With
 * no next step, it asks for one here first, as the PC does.
 */
class SaveSpotActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyBackground(WaypointApp.of(this).look.background.value)
    val app = WaypointApp.of(this)
    fun leave() {
      app.spotDraft = null
      finish()
    }
    setContent {
      BackHandler { leave() }
      WaypointTheme(app.look) {
        Column(Modifier.fillMaxSize().background(WaypointTheme.colors.background).safeDrawingPadding().imePadding()) {
          var project by remember { mutableStateOf<String?>(null) }
          var ready by remember { mutableStateOf(false) }
          var asked by rememberSaveable { mutableStateOf<String?>(null) }
          LaunchedEffect(Unit) {
            project = app.sessions.activeTaskTitle()
            ready = true
          }
          val question = asked
          when {
            question != null ->
              Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
                FormTitle(SavedSpots.TITLE)
                Text(question, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text)
                NextStepAnswer(
                  save = app.sessions::setSpotNext,
                  onSaved = { said ->
                    app.messages.say(UiMessage(said))
                    finish()
                  },
                  onDismiss = ::finish,
                )
              }
            ready ->
              SaveSpotForm(
                project,
                save = { form ->
                  when (val checked = app.sessions.saveSpot(form)) {
                    is SpotCheck.Problem -> checked.text
                    is SpotCheck.Ready -> {
                      app.spotDraft = null
                      val said = SavedSpots.savedReply(checked.project, checked.next)
                      if (SavedSpots.asksForNext(checked.next)) {
                        asked = said
                      } else {
                        app.messages.say(UiMessage(said))
                        finish()
                      }
                      null
                    }
                  }
                },
                onCancel = ::leave,
                draft = app.spotDraft,
                onTyped = { app.spotDraft = it },
              )
          }
        }
      }
    }
  }

  companion object {
    fun intent(context: Context) = Intent(context, SaveSpotActivity::class.java)
  }
}
