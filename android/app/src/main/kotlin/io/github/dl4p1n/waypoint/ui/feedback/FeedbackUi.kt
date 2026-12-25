package io.github.dl4p1n.waypoint.ui.feedback

import io.github.dl4p1n.waypoint.ui.common.CalmChange
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.common.Dialog
import io.github.dl4p1n.waypoint.core.Feedback
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

object FeedbackTags {
  const val LINK = "feedback-link"
  const val NOTE = "feedback-note"
  const val ADD = "feedback-add"
  const val NO_NOTE = "feedback-no-note"
  const val THANKS = "feedback-thanks"
}

private enum class Step { Link, Asking, Thanked }

/**
 * The PC's FeedbackPrompt on a card: a small last link, apart from the card's own buttons, that keeps the click as soon
 * as it's pressed, then offers one optional line in place, with Add and No note. Nothing is asked after that.
 * [keep] keeps the click and returns its id; [note] adds the line.
 */
@Composable
fun FeedbackLine(keep: suspend () -> Long, note: suspend (Long, String) -> Unit, modifier: Modifier = Modifier) {
  val scope = rememberCoroutineScope()
  var step by remember { mutableStateOf(Step.Link) }
  var kept by remember { mutableStateOf<Deferred<Long>?>(null) }
  // Each step fades up in place of the last: the link, the question, then thanks.
  CalmChange(step, modifier.fillMaxWidth()) { shown -> Column(Modifier.fillMaxWidth()) {
    when (shown) {
      Step.Link ->
        LinkButton(
          Feedback.DIDNT_HELP,
          onClick = {
            // Pressed once: the link goes while the click is kept, so it's never kept twice.
            step = Step.Asking
            kept = scope.async { keep() }
          },
          modifier = Modifier.offset(x = (-12).dp).testTag(FeedbackTags.LINK),
        )
      Step.Asking ->
        NoteBox(Feedback.ASK) { line ->
          step = Step.Thanked
          val click = kept
          if (click != null && !line.isNullOrBlank()) scope.launch { note(click.await(), line) }
        }
      Step.Thanked -> Thanks()
    }
  } }
}

/** The row menu's This didn't help...: the click is kept already, and this asks for the optional line, as the PC does above its list. */
@Composable
fun FeedbackNoteDialog(about: String?, onNote: (String?) -> Unit, onDismiss: () -> Unit) {
  val colors = WaypointTheme.colors
  Dialog(onDismissRequest = onDismiss) {
    Surface(color = colors.background, contentColor = colors.text, shape = RectangleShape, modifier = Modifier.dialogIn().border(1.dp, colors.rule)) {
      Column(Modifier.widthIn(max = 400.dp).padding(18.dp)) {
        NoteBox(Feedback.askFor(about)) { line ->
          onNote(line)
          onDismiss()
        }
      }
    }
  }
}

/** "Noted. Anything to add?", one line of up to 200 characters, then Add and No note. [done] gets the line, or null for none. */
@Composable
private fun NoteBox(ask: String, done: (String?) -> Unit) {
  val colors = WaypointTheme.colors
  var text by remember { mutableStateOf("") }
  Text(ask, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
  WaypointField(
    value = text,
    onValueChange = { text = it.take(Feedback.MAX_NOTE) },
    placeholder = Feedback.NOTE_HINT,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { done(text) }),
    modifier = Modifier.fillMaxWidth().testTag(FeedbackTags.NOTE),
  )
  Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    SecondaryButton(Feedback.ADD, onClick = { done(text) }, modifier = Modifier.testTag(FeedbackTags.ADD))
    LinkButton(Feedback.NO_NOTE, onClick = { done(null) }, modifier = Modifier.testTag(FeedbackTags.NO_NOTE))
  }
}

@Composable
private fun Thanks() {
  Text(
    Feedback.THANKS,
    style = MaterialTheme.typography.bodyMedium,
    color = WaypointTheme.colors.secondaryText,
    modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag(FeedbackTags.THANKS),
  )
}
