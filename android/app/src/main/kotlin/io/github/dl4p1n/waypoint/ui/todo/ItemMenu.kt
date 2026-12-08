package io.github.dl4p1n.waypoint.ui.todo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemRules
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.ui.common.PickDateDialog

/** A row's menu, in the PC's order: doing it, changing it, copying it, and Delete last, set apart. */
object MenuWords {
  const val DONE = "Done"
  const val REOPEN = "Reopen"
  const val RESCHEDULE = "Reschedule"
  const val RENAME = "Rename"
  const val STOP_REMINDERS = "Stop reminders"
  const val COPY = "Copy"
  const val DELETE = "Delete"
  const val TODAY = "Today"
  const val TOMORROW = "Tomorrow"
  const val NEXT_WEEK = "Next week"
  const val PICK_A_DATE = "Pick a date..."
  const val CANCEL = "Cancel"

  /** What an open item's menu offers, and what a done one's does. */
  fun entries(item: Item): List<String> =
    if (item.done) {
      listOf(REOPEN, COPY, DELETE)
    } else {
      listOfNotNull(DONE, RESCHEDULE, RENAME, STOP_REMINDERS.takeIf { ItemRules.mayHaveReminders(item) }, COPY, DELETE)
    }
}

private enum class OpenDialog { None, Reschedule, PickDate, Rename }

@Composable
fun ItemMenu(item: Item, viewModel: TodoViewModel) {
  val context = LocalContext.current
  var expanded by remember { mutableStateOf(false) }
  var dialog by remember { mutableStateOf(OpenDialog.None) }

  // The menu opens beside its button, which is what it's anchored to inside this box.
  Box {
    IconButton(onClick = { expanded = true }, modifier = Modifier.testTag(TodoTags.menu(item.id))) {
      Icon(painterResource(R.drawable.ic_more), contentDescription = "More for ${item.title}")
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      for (entry in MenuWords.entries(item)) {
        if (entry == MenuWords.DELETE) HorizontalDivider()
        DropdownMenuItem(
          text = { Text(entry) },
          modifier = Modifier.heightIn(min = 48.dp),
          onClick = {
            expanded = false
            when (entry) {
              MenuWords.DONE -> viewModel.finish(item)
              MenuWords.REOPEN -> viewModel.reopen(item)
              MenuWords.RESCHEDULE -> dialog = OpenDialog.Reschedule
              MenuWords.RENAME -> dialog = OpenDialog.Rename
              MenuWords.STOP_REMINDERS -> viewModel.stopReminders(item)
              MenuWords.COPY -> copy(context, item, viewModel)
              MenuWords.DELETE -> viewModel.delete(item)
            }
          },
        )
      }
    }
  }

  val today = viewModel.today()
  when (dialog) {
    OpenDialog.None -> Unit
    OpenDialog.Reschedule ->
      AlertDialog(
        onDismissRequest = { dialog = OpenDialog.None },
        title = { Text("${MenuWords.RESCHEDULE} ${item.title}") },
        text = {
          Column {
            listOf(MenuWords.TODAY to today, MenuWords.TOMORROW to today.plusDays(1), MenuWords.NEXT_WEEK to today.plusDays(7)).forEach { (label, date) ->
              TextButton(
                onClick = {
                  dialog = OpenDialog.None
                  viewModel.reschedule(item, date)
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
              ) {
                Text(label)
              }
            }
            TextButton(onClick = { dialog = OpenDialog.PickDate }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
              Text(MenuWords.PICK_A_DATE)
            }
          }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { dialog = OpenDialog.None }) { Text(MenuWords.CANCEL) } },
      )
    OpenDialog.PickDate ->
      PickDateDialog(
        initial = item.dueDate ?: today,
        onPicked = { viewModel.reschedule(item, it) },
        onDismiss = { dialog = OpenDialog.None },
        confirm = "Move",
      )
    OpenDialog.Rename -> RenameDialog(item, onRename = { viewModel.rename(item, it) }, onDismiss = { dialog = OpenDialog.None })
  }
}

@Composable
private fun RenameDialog(item: Item, onRename: (String) -> Unit, onDismiss: () -> Unit) {
  var title by remember { mutableStateOf(item.title) }
  val save = {
    onRename(title)
    onDismiss()
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(MenuWords.RENAME) },
    text = {
      OutlinedTextField(
        value = title,
        onValueChange = { title = it },
        label = { Text("Title") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (title.isNotBlank()) save() }),
        modifier = Modifier.fillMaxWidth(),
      )
    },
    confirmButton = { TextButton(onClick = save, enabled = title.isNotBlank()) { Text(MenuWords.RENAME) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(MenuWords.CANCEL) } },
  )
}

/** Copies the title. Android 13 and up shows its own note when something is copied, so the bar only speaks before that. */
private fun copy(context: Context, item: Item, viewModel: TodoViewModel) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(item.title, item.body ?: item.title))
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) viewModel.say(UiMessage(Messages.copied(item.title)))
}
