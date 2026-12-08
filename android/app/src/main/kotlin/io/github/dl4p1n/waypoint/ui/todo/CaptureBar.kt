package io.github.dl4p1n.waypoint.ui.todo

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.R

/**
 * The box at the bottom: type a line, and it's read for its day, time and repeat on the phone. [onAdd] returns true
 * when the line was used, which clears the box; a line it couldn't read stays to be fixed.
 */
@Composable
fun CaptureBar(onAdd: (String) -> Boolean, modifier: Modifier = Modifier) {
  var text by rememberSaveable { mutableStateOf("") }
  val send = { if (onAdd(text)) text = "" }

  Surface(tonalElevation = 3.dp, modifier = modifier.fillMaxWidth()) {
    Row(
      Modifier.navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text("Add something, like call mom at 4") },
        maxLines = 4,
        shape = MaterialTheme.shapes.extraLarge,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        modifier = Modifier.weight(1f).testTag(TodoTags.CAPTURE).semantics { contentDescription = "Add to To do" },
      )
      FilledIconButton(
        onClick = send,
        enabled = text.isNotBlank(),
        modifier = Modifier.padding(start = 8.dp).size(56.dp).testTag(TodoTags.CAPTURE_SEND),
      ) {
        Icon(painterResource(R.drawable.ic_send), contentDescription = "Add")
      }
    }
  }
}
