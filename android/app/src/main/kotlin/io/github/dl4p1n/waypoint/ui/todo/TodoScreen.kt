package io.github.dl4p1n.waypoint.ui.todo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroup
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.Messages
import kotlinx.coroutines.flow.collectLatest

/** Test tags, so UI tests find controls the way TalkBack does, by what they are. */
object TodoTags {
  const val LIST = "todo-list"
  const val CAPTURE = "quick-capture"
  const val CAPTURE_SEND = "quick-capture-send"
  const val ADD = "add-with-details"

  fun checkbox(id: Long) = "done-$id"

  fun menu(id: Long) = "menu-$id"
}

/** What a row can ask for. */
class RowActions(
  val onToggleDone: (Item) -> Unit,
  val onOpen: (Item) -> Unit,
  val menu: @Composable (Item) -> Unit = {},
)

@Composable
fun TodoRoute(
  viewModel: TodoViewModel,
  onOpen: (Item) -> Unit,
  bottomBar: @Composable () -> Unit = {},
  topNote: @Composable () -> Unit = {},
  menu: @Composable (Item) -> Unit = {},
  onAdd: (() -> Unit)? = null,
  snackbarHost: SnackbarHostState = remember { SnackbarHostState() },
) {
  val state by viewModel.state.collectAsStateWithLifecycle()

  // The newest message replaces any still showing, so Undo always means the latest change.
  LaunchedEffect(viewModel) {
    viewModel.messages.collectLatest { message ->
      snackbarHost.currentSnackbarData?.dismiss()
      val result =
        snackbarHost.showSnackbar(
          message = message.text,
          actionLabel = if (message.undo != null) "Undo" else null,
          duration = SnackbarDuration.Long,
        )
      if (result == SnackbarResult.ActionPerformed) viewModel.undo(message)
    }
  }

  TodoScreen(
    state = state,
    actions = RowActions(viewModel::toggleDone, onOpen, menu),
    onHideDone = viewModel::setHideDone,
    snackbarHost = snackbarHost,
    bottomBar = bottomBar,
    topNote = topNote,
    onAdd = onAdd,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodoScreen(
  state: TodoUiState,
  actions: RowActions,
  onHideDone: (Boolean) -> Unit,
  snackbarHost: SnackbarHostState,
  bottomBar: @Composable () -> Unit = {},
  topNote: @Composable () -> Unit = {},
  onAdd: (() -> Unit)? = null,
) {
  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("To do", modifier = Modifier.semantics { heading() }) },
        actions = {
          if (onAdd != null) {
            IconButton(onClick = onAdd, modifier = Modifier.testTag(TodoTags.ADD)) {
              Icon(painterResource(R.drawable.ic_add), contentDescription = "Add with details")
            }
          }
        },
      )
    },
    bottomBar = bottomBar,
    snackbarHost = { SnackbarHost(snackbarHost) },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      topNote()
      if (state.doneCount > 0 || state.hideDone) {
        FilterChip(
          selected = state.hideDone,
          onClick = { onHideDone(!state.hideDone) },
          label = { Text(ItemGroups.hideDoneLabel(state.doneCount)) },
          modifier = Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp),
        )
      }
      if (state.isEmpty) {
        EmptyState(Modifier.weight(1f))
      } else {
        TodoList(state.groups, actions, Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
  Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
    Text(
      Messages.NOTHING_YET,
      style = MaterialTheme.typography.titleMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
fun TodoList(groups: List<ItemGroup>, actions: RowActions, modifier: Modifier = Modifier) {
  LazyColumn(modifier.fillMaxWidth().testTag(TodoTags.LIST), contentPadding = PaddingValues(bottom = 16.dp)) {
    groups.forEach { group ->
      item(key = "group-${group.label}") { GroupHeading(group.label) }
      group.rows.forEach { row ->
        item(key = row.item.id) { ItemRowView(row.item, actions, indent = false) }
        items(row.steps, key = { it.id }) { step -> ItemRowView(step, actions, indent = true) }
      }
    }
  }
}

/** A day's heading. Overdue is one more quiet heading, never red and never counted. */
@Composable
private fun GroupHeading(label: String) {
  Text(
    label,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 4.dp).semantics { heading() },
  )
}

@Composable
private fun ItemRowView(item: Item, actions: RowActions, indent: Boolean) {
  val detail = ItemGroups.rowDetail(item)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (indent) 32.dp else 4.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // The checkbox is the main way things get done, so its target is the full height of the row.
    Box(
      Modifier.size(64.dp)
        .toggleable(value = item.done, role = Role.Checkbox, onValueChange = { actions.onToggleDone(item) })
        .semantics {
          contentDescription = item.title
          stateDescription = if (item.done) "Done" else "Not done"
        }
        .testTag(TodoTags.checkbox(item.id)),
      contentAlignment = Alignment.Center,
    ) {
      Checkbox(checked = item.done, onCheckedChange = null, modifier = Modifier.scale(1.25f))
    }
    Column(
      Modifier.weight(1f)
        .heightIn(min = 56.dp)
        .clickable(onClickLabel = "Open") { actions.onOpen(item) }
        .padding(horizontal = 8.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(
        item.title,
        style = MaterialTheme.typography.bodyLarge,
        textDecoration = if (item.done) TextDecoration.LineThrough else null,
        color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
      )
      if (detail.isNotEmpty()) {
        Spacer(Modifier.size(2.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    actions.menu(item)
  }
}
