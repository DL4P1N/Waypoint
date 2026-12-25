package io.github.dl4p1n.waypoint.ui.lists

import io.github.dl4p1n.waypoint.ui.common.dialogIn
import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.calmColor
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import io.github.dl4p1n.waypoint.ui.common.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageHeader
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.RowWords
import io.github.dl4p1n.waypoint.ui.common.SectionHeading
import io.github.dl4p1n.waypoint.ui.common.SquareButton
import io.github.dl4p1n.waypoint.ui.common.TopBarRow
import io.github.dl4p1n.waypoint.ui.common.UndoBarHost
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.common.panelRow
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.graphics.Color
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** One list, opened from the Lists page or another page such as Notes. [listId] 0 is Shopping. */
@Serializable data class OpenList(val listId: Long = Lists.SHOPPING_ID) : NavKey

object ListsTags {
  const val NEW_LIST = "lists-new"
  const val NAME_FIELD = "lists-name-field"
  const val ADD_ITEM = "lists-add-item"
  const val START_OVER = "lists-start-over"
  const val LIST_OPTIONS = "lists-options"

  fun list(id: Long) = "lists-list-$id"

  fun entry(id: Long) = "lists-entry-$id"

  fun checkbox(id: Long) = "lists-check-$id"
}

/**
 * The one ListsViewModel the Lists page and its open list share, kept by the activity so a list's message outlives
 * the list's screen. Outside an activity (a test), it's the nearest owner's.
 */
@Composable
fun listsViewModel(): ListsViewModel {
  val app = WaypointApp.of(LocalContext.current)
  val owner = LocalActivity.current as? ViewModelStoreOwner ?: LocalViewModelStoreOwner.current!!
  return viewModel(viewModelStoreOwner = owner) { ListsViewModel(app.lists) }
}

/** The Lists page as the shell shows it. */
@Composable
fun ListsScreen() {
  val nav = LocalAppNav.current
  ListsRoute(listsViewModel(), onOpen = { nav?.open(OpenList(it)) })
}

/** Screens that open over the Lists page: an open list. Open one with LocalAppNav.current?.open(OpenList(id)). */
fun EntryProviderScope<NavKey>.listsEntries() {
  entry<OpenList> { key ->
    val nav = LocalAppNav.current
    ListRoute(listsViewModel(), key.listId, onClose = { nav?.back() })
  }
}

/**
 * The Lists page: Shopping first, then the user's own lists, each with how much is left, as the PC's Notes column
 * shows them ("Packing  ·  2 left"). A list opens with a tap. Hold and drag a list to move it, or use its ⋯.
 */
@Composable
fun ListsRoute(viewModel: ListsViewModel, onOpen: (Long) -> Unit) {
  val lists by viewModel.lists.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  var naming by rememberSaveable { mutableStateOf(false) }
  var renaming by rememberSaveable { mutableStateOf<String?>(null) }
  val order = rememberDragOrder<String>(onDrop = { viewModel.orderLists(it) })
  val haptics = dragHaptics()
  ShowListMessages(viewModel, snackbar)

  Scaffold(
    topBar = {
      TopBarRow(
        "Lists",
        Modifier.statusBarsPadding(),
        end = { SquareButton(onClick = { naming = true }, icon = R.drawable.ic_add, description = Lists.NEW_LIST, modifier = Modifier.testTag(ListsTags.NEW_LIST)) },
      )
    },
    snackbarHost = { UndoBarHost(snackbar) },
    containerColor = WaypointTheme.colors.background,
    contentColor = WaypointTheme.colors.text,
  ) { padding ->
    val all = lists ?: return@Scaffold
    val own = all.filterNot { it.isShopping }
    val shown = order.shown(own.map { it.name })
    val shopping = all.firstOrNull { it.isShopping }
    // A LazyColumn keyed by list, so lists fade in and out and slide to new places; the one being held follows the
    // finger instead.
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "header", contentType = "header") {
        Column {
          PageHeader("Lists", sub = ListsWords.summary(all), titleModifier = Modifier.testTag(PageTags.TITLE))
          SectionHeading(ListsWords.YOUR_LISTS)
        }
      }
      shopping?.let { item(key = "list-${it.id}", contentType = "list") { ListRow(it, first = true, onOpen = { onOpen(it.id) }, modifier = calmItem()) } }
      for ((at, name) in shown.withIndex()) {
        val list = own.firstOrNull { it.name == name } ?: continue
        item(key = "list-${list.id}", contentType = "list") {
          ListRow(
            list,
            first = shopping == null && at == 0,
            onOpen = { onOpen(list.id) },
            dragging = order.dragging == name,
            modifier = calmItem(held = order.dragging == name).dragToReorder(order, name, haptics),
            menu = { close ->
              WaypointMenuItem(
                Lists.RENAME,
                onClick = {
                  close()
                  renaming = list.name
                },
              )
              if (at > 0) {
                WaypointMenuItem(
                  Lists.MOVE_UP,
                  onClick = {
                    close()
                    viewModel.moveList(list.name, -1)
                  },
                )
              }
              if (at < shown.lastIndex) {
                WaypointMenuItem(
                  Lists.MOVE_DOWN,
                  onClick = {
                    close()
                    viewModel.moveList(list.name, 1)
                  },
                )
              }
              WaypointMenuDivider()
              WaypointMenuItem(
                Lists.DELETE_LIST,
                onClick = {
                  close()
                  viewModel.deleteList(list.name)
                },
              )
            },
          )
        }
      }
    }
  }

  if (naming) {
    NameDialog(
      heading = Lists.NEW_LIST,
      initial = "",
      label = Lists.NEW_LIST_HINT,
      confirm = Lists.ADD,
      onSave = { name -> viewModel.createList(name) },
      onDone = { made ->
        naming = false
        scope.launch { openWhenRead(viewModel, made, onOpen) }
      },
      onDismiss = { naming = false },
    )
  }
  renaming?.let { name ->
    NameDialog(
      heading = Lists.RENAME,
      initial = name,
      label = Lists.LIST_NAME,
      confirm = Lists.RENAME,
      onSave = { newName -> viewModel.renameList(name, newName) },
      onDone = { renaming = null },
      onDismiss = { renaming = null },
    )
  }
}

/** A new list shows up in the lists a moment after it's made, so it's opened once it's there. */
private suspend fun openWhenRead(viewModel: ListsViewModel, made: ListEdit, onOpen: (Long) -> Unit) {
  onOpen(viewModel.lists.mapNotNull { lists -> lists?.firstOrNull { Lists.same(it.name, made.name) }?.id }.first())
}

/** The Lists page's words, the same on the iPhone. */
object ListsWords {
  const val YOUR_LISTS = "Your lists"
  const val LEFT = "Left"
  const val CHECKED = "Checked"
  const val EMPTY = "empty"

  /** "4 lists  ·  8 things left". */
  fun summary(lists: List<ListOverview>): String {
    val left = lists.sumOf { it.openCount }
    val count = if (lists.size == 1) "1 list" else "${lists.size} lists"
    return "$count  ·  $left ${if (left == 1) "thing" else "things"} left"
  }

  /** "3 left of 4", under an open list's title. */
  fun leftOf(list: ListOverview): String? = if (list.entries.isEmpty()) null else "${list.openCount} left of ${list.entries.size}"

  /** The first few open things, under a list's name. */
  fun preview(list: ListOverview): String = list.entries.filter { !it.done }.take(3).joinToString(", ") { it.text }
}

/** A list in the panel, as in the mockup: its name over the first few things on it, "3 left ›" (or "empty ›"), and its ⋯. */
@Composable
private fun ListRow(
  list: ListOverview,
  first: Boolean,
  onOpen: () -> Unit,
  modifier: Modifier = Modifier,
  dragging: Boolean = false,
  menu: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
  val colors = WaypointTheme.colors
  var open by remember { mutableStateOf(false) }
  Row(
    modifier
      .fillMaxWidth()
      .panelRow(first)
      .background(calmColor(if (dragging) colors.surfaceHover else colors.surfaceHover.copy(alpha = 0f)))
      .focusRing()
      .clickable(onClickLabel = "Open", onClick = onOpen)
      .heightIn(min = 52.dp)
      .padding(start = 14.dp, end = if (menu != null) 2.dp else 14.dp)
      .testTag(ListsTags.list(list.id)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RowWords(
      list.name,
      detail = ListsWords.preview(list),
      end = if (list.entries.isEmpty()) ListsWords.EMPTY else "${list.openCount} left",
      chevron = true,
    )
    if (menu != null) {
      Box {
        MoreButton(onClick = { open = true }, description = "More for ${list.name}")
        WaypointMenu(expanded = open, onDismissRequest = { open = false }) { menu { open = false } }
      }
    }
  }
}

/**
 * The PC's name form (New list, Rename): a heading, one box, then Cancel and the action. A name that can't be used
 * says why under the box, and the form stays open to fix it.
 */
@Composable
fun NameDialog(
  heading: String,
  initial: String,
  label: String,
  confirm: String,
  onSave: suspend (String) -> ListEdit,
  onDone: (ListEdit) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
  var problem by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  val save: () -> Unit = {
    scope.launch {
      val result = onSave(name.text)
      if (result.problem != null) problem = result.problem else onDone(result)
    }
  }
  LaunchedEffect(Unit) { focus.requestFocus() }
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.dialogIn(),
    title = { Text(heading, style = MaterialTheme.typography.titleMedium) },
    text = {
      OutlinedTextField(
        value = name,
        onValueChange = {
          name = it
          problem = null
        },
        label = { Text(label) },
        singleLine = true,
        isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save() }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag(ListsTags.NAME_FIELD),
      )
    },
    confirmButton = { ButtonPair(confirm = confirm, onConfirm = save, onDismiss = onDismiss) },
  )
}

/** Shows the shared message on this screen's bar, and runs its Undo. It stays for the other screen if this one closes. */
@Composable
fun ShowListMessages(viewModel: ListsViewModel, host: SnackbarHostState) {
  val message by viewModel.message.collectAsStateWithLifecycle()
  LaunchedEffect(message) {
    val shown = message ?: return@LaunchedEffect
    val result = host.showSnackbar(shown.text, actionLabel = if (shown.undo != null) "Undo" else null, duration = SnackbarDuration.Long)
    if (result == SnackbarResult.ActionPerformed) viewModel.undo(shown) else viewModel.clear(shown)
  }
}
