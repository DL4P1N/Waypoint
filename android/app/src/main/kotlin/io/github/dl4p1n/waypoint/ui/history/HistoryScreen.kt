package io.github.dl4p1n.waypoint.ui.history

import io.github.dl4p1n.waypoint.ui.common.PageSwap
import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.settleIn
import io.github.dl4p1n.waypoint.ui.common.rememberArrivals
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.history.HistoryFilter
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.history.HistoryRules
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.data.HistoryRepository
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.DoneBox
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.panelRow
import androidx.compose.foundation.lazy.itemsIndexed
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import kotlinx.coroutines.flow.collectLatest

/** Test tags, so UI tests find controls the way TalkBack does, by what they are. */
object HistoryTags {
  const val SEARCH = "history-search"
  const val LIST = "history-list"
  const val EMPTY = "history-empty"

  fun filter(filter: HistoryFilter) = "history-filter-${filter.name}"

  fun box(id: Long) = "history-box-$id"

  fun menu(id: Long) = "history-menu-$id"
}

/** The History page, wired to the app's data. [found] is a search Find anywhere opened it on. */
@Composable
fun HistoryScreen(found: String? = null) {
  val app = WaypointApp.of(LocalContext.current)
  val history = viewModel {
    val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    HistoryViewModel(
      HistoryRepository(app.database, app.repository),
      object : HistoryPrefs {
        override var view: String?
          get() = prefs.getString("history_view", null)
          set(value) = prefs.edit().putString("history_view", value).apply()
      },
    )
  }
  if (found != null) LaunchedEffect(found) { history.showFound(found) }
  HistoryRoute(history)
}

/**
 * What's been done, canceled, put back, or gone by, newest first. The chips pick which, and the search narrows them.
 * Unchecking a row puts it back on To do. Nothing is added here.
 */
@Composable
fun HistoryRoute(viewModel: HistoryViewModel, snackbarHost: SnackbarHostState = remember { SnackbarHostState() }) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val search by viewModel.searchText.collectAsStateWithLifecycle()
  val context = LocalContext.current

  // The newest message replaces any still showing, so Undo always means the latest change.
  LaunchedEffect(viewModel) {
    viewModel.messages.collectLatest { message ->
      snackbarHost.currentSnackbarData?.dismiss()
      val result =
        snackbarHost.showSnackbar(message.text, actionLabel = if (message.undo != null) "Undo" else null, duration = SnackbarDuration.Long)
      if (result == SnackbarResult.ActionPerformed) viewModel.undo(message)
    }
  }

  PageScaffold(title = HistoryRules.title(state.filter), snackbarHost = snackbarHost) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      SearchField(search, viewModel::search)
      Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = PageMargins.Start),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        for (view in HistoryFilter.entries) {
          ChoiceChip(view.label, view == state.filter, { viewModel.pick(view) }, Modifier.testTag(HistoryTags.filter(view)))
        }
      }
      // Another filter, or the rows giving way to "nothing here", fades up in place; a row put back or deleted folds away.
      PageSwap(state, Modifier.fillMaxWidth().weight(1f), key = { Triple(it.loaded, it.filter, it.rows.isEmpty()) }) { shown ->
        val arrivals = rememberArrivals(shown.rows.map { it.id })
        when {
          !shown.loaded -> Box(Modifier.fillMaxSize())
          shown.rows.isEmpty() ->
            Text(
              HistoryRules.emptyText(shown.filter, shown.search),
              style = MaterialTheme.typography.bodyMedium,
              color = WaypointTheme.colors.secondaryText,
              modifier = Modifier.fillMaxSize().padding(start = PageMargins.Start, end = PageMargins.End, top = 16.dp).testTag(HistoryTags.EMPTY),
            )
          else ->
            LazyColumn(Modifier.fillMaxSize().testTag(HistoryTags.LIST), contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)) {
              itemsIndexed(shown.rows, key = { _, row -> row.id }) { at, row ->
                HistoryRowView(
                  row,
                  first = at == 0,
                  onReopen = { viewModel.reopen(row) },
                  onDelete = { viewModel.delete(row) },
                  onCopy = { copy(context, row, viewModel) },
                  modifier = calmItem().settleIn(arrivals.isNew(row.id)),
                )
              }
            }
        }
      }
    }
  }
}

@Composable
private fun SearchField(text: String, onChange: (String) -> Unit) {
  val colors = WaypointTheme.colors
  OutlinedTextField(
    value = text,
    onValueChange = onChange,
    placeholder = { Text(HistoryRules.SEARCH_HINT) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    trailingIcon =
      if (text.isNotEmpty()) {
        {
          IconButton(onClick = { onChange("") }, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.secondaryText)) {
            Icon(painterResource(R.drawable.ic_dismiss), contentDescription = "Clear search", modifier = Modifier.size(20.dp))
          }
        }
      } else {
        null
      },
    colors =
      OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surface,
        unfocusedContainerColor = colors.surface,
        unfocusedBorderColor = colors.rule,
        focusedBorderColor = colors.accent,
        focusedPlaceholderColor = colors.secondaryText,
        unfocusedPlaceholderColor = colors.secondaryText,
      ),
    modifier =
      Modifier.fillMaxWidth()
        .padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp, bottom = 4.dp)
        .semantics { contentDescription = HistoryRules.SEARCH_HINT }
        .testTag(HistoryTags.SEARCH),
  )
}

@Composable
private fun HistoryRowView(row: HistoryRow, first: Boolean, onReopen: () -> Unit, onDelete: () -> Unit, onCopy: () -> Unit, modifier: Modifier = Modifier) {
  val finished = WaypointTheme.colors.finished
  Row(
    modifier.fillMaxWidth().panelRow(first).heightIn(min = 56.dp).padding(start = 0.dp, end = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // A row that can't be put back has no box, but keeps its place, so the titles line up.
    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
      if (row.canReopen) {
        val press = remember { MutableInteractionSource() }
        val pressed by press.collectIsPressedAsState()
        Box(
          Modifier.size(52.dp)
            .toggleable(
              value = true,
              interactionSource = press,
              indication = ripple(bounded = false, radius = 24.dp),
              role = Role.Checkbox,
              onValueChange = { onReopen() },
            )
            .semantics {
              contentDescription = HistoryRules.reopenName(row.title)
              stateDescription = Messages.DONE
              onClick(label = HistoryRules.BOX_HINT) {
                onReopen()
                true
              }
            }
            .testTag(HistoryTags.box(row.id)),
          contentAlignment = Alignment.Center,
        ) {
          DoneBox(done = true, pressed = pressed)
        }
      }
    }
    Column(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
      Text(
        row.title,
        style = MaterialTheme.typography.bodyLarge,
        textDecoration = if (row.struck) TextDecoration.LineThrough else null,
        color = finished,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
      )
      Text(row.details, style = MaterialTheme.typography.bodyMedium, color = finished)
    }
    RowMenu(row, onReopen, onDelete, onCopy)
  }
}

@Composable
private fun RowMenu(row: HistoryRow, onReopen: () -> Unit, onDelete: () -> Unit, onCopy: () -> Unit) {
  var expanded by remember { mutableStateOf(false) }
  Box {
    MoreButton(onClick = { expanded = true }, description = HistoryRules.menuName(row), modifier = Modifier.testTag(HistoryTags.menu(row.id)))
    WaypointMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      for (entry in HistoryRules.menu(row)) {
        if (entry == HistoryRules.DELETE) WaypointMenuDivider()
        WaypointMenuItem(
          entry,
          onClick = {
            expanded = false
            when (entry) {
              HistoryRules.REOPEN -> onReopen()
              HistoryRules.COPY_TITLE -> onCopy()
              HistoryRules.DELETE -> onDelete()
            }
          },
        )
      }
    }
  }
}

/** Copies the title. Android 13 and up shows its own note when something is copied, so the bar only speaks before that. */
private fun copy(context: Context, row: HistoryRow, viewModel: HistoryViewModel) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(row.title, row.title))
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) viewModel.say(UiMessage(Messages.copied(row.title)))
}

/**
 * Screens that open over the History page, such as a form. Register each with entry<YourKey> { ... } here, with its
 * key in this package, and open it with LocalAppNav.current?.open(YourKey(...)).
 */
fun EntryProviderScope<NavKey>.historyEntries() {
  entry<HistoryFound> { key -> HistoryScreen(found = key.words) }
}

/** History opened from Find anywhere: every close in force, searched for what was found. */
@Serializable data class HistoryFound(val words: String) : NavKey
