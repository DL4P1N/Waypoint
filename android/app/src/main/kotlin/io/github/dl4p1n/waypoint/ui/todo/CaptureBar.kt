package io.github.dl4p1n.waypoint.ui.todo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.CaptureDraft
import io.github.dl4p1n.waypoint.core.TodoPageWords
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The box at the bottom, as the PC's Ask box: square, the surface fill, no frame until it's typed in, then a 1 dp
 * accent frame. A line is read on the phone for its day, time and repeat. The keyboard's Send adds it, and so does the
 * square button beside it, filled with the accent once there's something to add. [onAdd] returns true when the line
 * was used, which clears the box; a line it couldn't read stays to be fixed. [drafts] brings in text from outside the
 * app (shared to Waypoint, or the Quick Settings tile), which goes in the box with the keyboard up.
 */
@Composable
fun CaptureBar(onAdd: (String) -> Boolean, modifier: Modifier = Modifier, drafts: MutableStateFlow<String?>? = null) {
  val colors = WaypointTheme.colors
  var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
  val text = field.text
  var focused by remember { mutableStateOf(false) }
  val send = { if (onAdd(text)) field = TextFieldValue("") }
  val canSend = text.isNotBlank()
  val focus = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current

  // Shared text or the Quick Settings tile: the line goes in the box, ready to fix or send.
  val draft = drafts?.collectAsStateWithLifecycle()?.value
  LaunchedEffect(draft) {
    if (draft == null) return@LaunchedEffect
    val merged = CaptureDraft.merged(field.text, draft)
    field = TextFieldValue(merged, TextRange(merged.length))
    drafts.value = null
    focus.requestFocus()
    keyboard?.show()
  }

  Column(modifier.fillMaxWidth().background(colors.background).navigationBarsPadding().imePadding()) {
    HorizontalDivider(color = colors.rule)
    Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      BasicTextField(
        value = field,
        onValueChange = { field = it },
        maxLines = 4,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.text),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        modifier =
          Modifier.weight(1f)
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .testTag(TodoTags.CAPTURE)
            .semantics { contentDescription = "Add to To do" },
        decorationBox = { field ->
          Box(
            Modifier.fillMaxWidth()
              .heightIn(min = 48.dp)
              .background(colors.surface)
              .border(1.dp, if (focused) colors.accent else colors.surface)
              .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
          ) {
            if (text.isEmpty()) Text(TodoPageWords.CAPTURE_HINT, style = MaterialTheme.typography.bodyLarge, color = colors.secondaryText)
            field()
          }
        },
      )
      Box(
        Modifier.padding(start = 8.dp)
          .size(48.dp)
          .background(if (canSend) colors.accent else colors.background)
          .border(1.dp, if (canSend) colors.accent else colors.rule)
          .clickable(enabled = canSend, role = Role.Button, onClickLabel = "Add") { send() }
          .semantics { contentDescription = "Add" }
          .testTag(TodoTags.CAPTURE_SEND),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(R.drawable.ic_send), contentDescription = null, tint = if (canSend) colors.onAccent else colors.quiet, modifier = Modifier.size(22.dp))
      }
    }
  }
}
