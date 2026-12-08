package io.github.dl4p1n.waypoint.ui.session

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.ui.card.MainButton
import io.github.dl4p1n.waypoint.ui.card.PlainButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import kotlinx.coroutines.launch

/**
 * The Save my spot form, the PC's SaveSpotWindow: project, where it stopped, the next step, links and loose thoughts.
 * [save] returns the problem to show, or null once it's saved.
 */
@Composable
fun SaveSpotForm(project: String?, save: suspend (SpotForm) -> String?, onCancel: () -> Unit, modifier: Modifier = Modifier) {
  var form by remember { mutableStateOf(SpotForm(project.orEmpty(), "", "", "", "")) }
  var problem by rememberSaveable { mutableStateOf<String?>(null) }
  var saving by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()

  Column(modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
    Text(SavedSpots.TITLE, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
    Field(SavedSpots.PROJECT, form.project, SavedSpots.PROJECT_HINT) { form = form.copy(project = it) }
    Field(SavedSpots.STOPPED, form.stopped, SavedSpots.STOPPED_HINT) { form = form.copy(stopped = it) }
    Field(SavedSpots.NEXT, form.next, SavedSpots.NEXT_HINT) { form = form.copy(next = it) }
    Field(SavedSpots.LINKS, form.links, null, lines = true) { form = form.copy(links = it) }
    Field(SavedSpots.THOUGHTS, form.thoughts, null, lines = true) { form = form.copy(thoughts = it) }
    problem?.let {
      Text(
        it,
        modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
      PlainButton(SavedSpots.CANCEL, onCancel)
      MainButton(
        SavedSpots.SAVE,
        {
          saving = true
          scope.launch {
            try {
              problem = save(form)
            } finally {
              saving = false
            }
          }
        },
        enabled = !saving,
      )
    }
  }
}

@Composable
private fun Field(label: String, value: String, hint: String?, lines: Boolean = false, onChange: (String) -> Unit) {
  Text(
    label,
    modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = Modifier.fillMaxWidth().heightIn(min = if (lines) 72.dp else 0.dp).testTag(label),
    placeholder = hint?.let { { Text(it) } },
    singleLine = !lines,
    minLines = if (lines) 2 else 1,
    shape = RectangleShape,
    textStyle = MaterialTheme.typography.bodyLarge,
    colors =
      OutlinedTextFieldDefaults.colors(
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        cursorColor = MaterialTheme.colorScheme.primary,
      ),
  )
}

/** Save my spot over another screen, such as the reminder card, which stays up behind it. */
@Composable
fun SaveSpotDialog(project: String?, save: suspend (SpotForm) -> String?, onDismiss: () -> Unit) {
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(
      modifier = Modifier.fillMaxWidth().padding(16.dp).imePadding(),
      shape = RectangleShape,
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
      SaveSpotForm(project, save, onDismiss)
    }
  }
}

/** The form on its own screen, for a Save my spot button anywhere. What it says once saved shows on To do's bar. */
class SaveSpotActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val app = WaypointApp.of(this)
    setContent {
      WaypointTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          var project by remember { mutableStateOf<String?>(null) }
          var ready by remember { mutableStateOf(false) }
          androidx.compose.runtime.LaunchedEffect(Unit) {
            project = app.sessions.activeTaskTitle()
            ready = true
          }
          if (ready) {
            SaveSpotForm(
              project,
              save = { form ->
                when (val checked = app.sessions.saveSpot(form)) {
                  is SpotCheck.Problem -> checked.text
                  is SpotCheck.Ready -> {
                    app.messages.say(UiMessage(SavedSpots.savedReply(checked.project, checked.next)))
                    finish()
                    null
                  }
                }
              },
              onCancel = ::finish,
              modifier = Modifier.safeDrawingPadding(),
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
