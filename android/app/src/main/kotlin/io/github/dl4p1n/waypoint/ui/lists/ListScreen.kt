package io.github.dl4p1n.waypoint.ui.lists

import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.calmColor
import io.github.dl4p1n.waypoint.ui.common.settleIn
import io.github.dl4p1n.waypoint.ui.common.rememberArrivals
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.BackButton
import io.github.dl4p1n.waypoint.ui.common.PageHeader
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.SectionHeading
import io.github.dl4p1n.waypoint.ui.common.SmallButton
import io.github.dl4p1n.waypoint.ui.common.SquareButton
import io.github.dl4p1n.waypoint.ui.common.TopBarRow
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.common.panelRow
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.Color
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.TickBox
import io.github.dl4p1n.waypoint.ui.common.UndoBarHost
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/**
 * One list, as the PC's ListsView shows it: the title with Start over and the list's ⋯, the entries, and Add item
 * right under the last one. A box checks an entry off; a tap on its words changes them. Hold and drag an entry to
 * move it, or use its ⋯. Shopping drops what's checked, keeps its name, and keeps the order things were added.
 */
@Composable
fun ListRoute(viewModel: ListsViewModel, listId: Long, onClose: () -> Unit) {
  val lists by viewModel.lists.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  ShowListMessages(viewModel, snackbar)
  val list = lists?.firstOrNull { it.id == listId }

  // A list deleted, here or by its Undo elsewhere, closes. Its message stays up on the Lists page.
  LaunchedEffect(lists != null && list == null) { if (lists != null && list == null) onClose() }

  var renaming by rememberSaveable { mutableStateOf(false) }
  var options by remember { mutableStateOf(false) }
  val colors = WaypointTheme.colors

  Scaffold(
    topBar = {
      TopBarRow(
        "All lists",
        Modifier.statusBarsPadding(),
        quietName = true,
        button = { BackButton("Back to all lists", onBack = onClose) },
        end = {
          AppearWith(list?.takeIf { it.canStartOver }, fold = false) { shown ->
            SmallButton(Lists.START_OVER, onClick = { viewModel.startOver(shown.name) }, modifier = Modifier.testTag(ListsTags.START_OVER))
          }
          if (list != null && !list.isShopping) {
            Box {
              SquareButton(onClick = { options = true }, icon = R.drawable.ic_more_horiz, description = Lists.LIST_OPTIONS, modifier = Modifier.testTag(ListsTags.LIST_OPTIONS))
              WaypointMenu(expanded = options, onDismissRequest = { options = false }) {
                WaypointMenuItem(
                  Lists.RENAME,
                  onClick = {
                    options = false
                    renaming = true
                  },
                )
                WaypointMenuDivider()
                WaypointMenuItem(
                  Lists.DELETE_LIST,
                  onClick = {
                    options = false
                    viewModel.deleteList(list.name)
                  },
                )
              }
            }
          }
        },
      )
    },
    bottomBar = { if (list != null) AddItem(onAdd = { viewModel.add(list.name, it) }) },
    snackbarHost = { UndoBarHost(snackbar) },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    if (list != null) Entries(list, viewModel, Modifier.padding(padding))
  }

  if (renaming && list != null) {
    NameDialog(
      heading = Lists.RENAME,
      initial = list.name,
      label = Lists.LIST_NAME,
      confirm = Lists.RENAME,
      onSave = { newName -> viewModel.renameList(list.name, newName) },
      onDone = { renaming = false },
      onDismiss = { renaming = false },
    )
  }
}

@Composable
private fun Entries(list: ListOverview, viewModel: ListsViewModel, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  var editing by rememberSaveable { mutableStateOf<Long?>(null) }
  val byId = list.entries.associateBy { it.id }
  val order = rememberDragOrder<Long>(onDrop = { viewModel.orderEntries(list.name, it) }, canSwap = { a, b -> byId[a]?.done == byId[b]?.done })
  // Left, then Checked, each in the shown order. While a row is held that order is frozen, and an entry checked off
  // meanwhile (by sync, or a second finger) still goes under Checked, so each heading comes once.
  val (open, checked) = order.shown(list.entries.map { it.id }).mapNotNull { byId[it] }.partition { !it.done }
  val haptics = dragHaptics()
  val arrivals = rememberArrivals(list.entries.map { it.id })

  // A LazyColumn keyed by entry, so rows fade in and out and slide to new places: a checked-off entry glides from
  // Left down to Checked. The row being held follows the finger instead, with no placement animation of its own.
  LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
    item(key = "header", contentType = "header") {
      PageHeader(list.name, sub = ListsWords.leftOf(list), titleModifier = Modifier.testTag(PageTags.TITLE))
    }
    if (list.entries.isEmpty()) {
      item(key = "empty", contentType = "empty") {
        Text(
          Lists.emptyText(list.name),
          style = MaterialTheme.typography.bodyMedium,
          color = colors.quiet,
          modifier =
            calmItem(held = true)
              .padding(start = PageMargins.Start, end = PageMargins.End, top = 16.dp, bottom = 8.dp),
        )
      }
    }
    for ((done, group) in listOf(false to open, true to checked)) {
      if (group.isEmpty()) continue
      item(key = if (done) "heading-checked" else "heading-left", contentType = "heading") {
        SectionHeading(
          if (done) ListsWords.CHECKED else ListsWords.LEFT,
          calmItem(),
        )
      }
      for ((at, entry) in group.withIndex()) {
        val first = at == 0
        val canUp = at > 0
        val canDown = at < group.lastIndex
        item(key = entry.id, contentType = "entry") {
          val held = order.dragging == entry.id
          val calm = calmItem(held).settleIn(arrivals.isNew(entry.id))
          EntryRow(
            entry,
            first = first,
            editing = editing == entry.id,
            dragging = held,
            onDone = { viewModel.setDone(entry, it) },
            onEdit = { editing = entry.id },
            onEdited = { text ->
              if (editing == entry.id) editing = null
              viewModel.edit(entry, text)
            },
            modifier = if (list.isShopping) calm else calm.dragToReorder(order, entry.id, haptics),
            menu = { close ->
              if (!list.isShopping && canUp) {
                WaypointMenuItem(
                  Lists.MOVE_UP,
                  onClick = {
                    close()
                    viewModel.moveEntry(list, entry, -1)
                  },
                )
              }
              if (!list.isShopping && canDown) {
                WaypointMenuItem(
                  Lists.MOVE_DOWN,
                  onClick = {
                    close()
                    viewModel.moveEntry(list, entry, 1)
                  },
                )
              }
              if (!list.isShopping && (canUp || canDown)) WaypointMenuDivider()
              WaypointMenuItem(
                Lists.DELETE,
                onClick = {
                  close()
                  viewModel.delete(entry)
                },
              )
            },
          )
        }
      }
    }
  }
}

@Composable
private fun EntryRow(
  entry: ListEntry,
  first: Boolean,
  editing: Boolean,
  dragging: Boolean,
  onDone: (Boolean) -> Unit,
  onEdit: () -> Unit,
  onEdited: (String) -> Unit,
  menu: @Composable (close: () -> Unit) -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  var open by remember { mutableStateOf(false) }
  Row(
    modifier
      .fillMaxWidth()
      .panelRow(first)
      .background(calmColor(if (dragging) colors.surfaceHover else colors.surfaceHover.copy(alpha = 0f)))
      .heightIn(min = 48.dp)
      .padding(start = 2.dp, end = 2.dp)
      .testTag(ListsTags.entry(entry.id)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier.size(48.dp)
        .focusRing()
        .toggleable(entry.done, interaction, indication = null, role = Role.Checkbox, onValueChange = onDone)
        .semantics { contentDescription = entry.text }
        .testTag(ListsTags.checkbox(entry.id)),
      contentAlignment = Alignment.Center,
    ) {
      TickBox(entry.done, pressed = pressed)
    }
    if (editing) {
      EditBox(entry.text, onEdited, Modifier.weight(1f))
    } else {
      Text(
        entry.text,
        style = MaterialTheme.typography.bodyLarge,
        color = calmColor(if (entry.done) colors.finished else colors.text),
        textDecoration = if (entry.done) TextDecoration.LineThrough else null,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).clickable(onClickLabel = "Change it", onClick = onEdit).padding(start = 4.dp, top = 12.dp, bottom = 12.dp),
      )
    }
    Box {
      MoreButton(onClick = { open = true }, description = "More for ${entry.text}")
      WaypointMenu(expanded = open, onDismissRequest = { open = false }) { menu { open = false } }
    }
  }
}

/** The words of an entry, being changed in place. Done on the keyboard, or leaving the box, saves them. */
@Composable
private fun EditBox(text: String, onEdited: (String) -> Unit, modifier: Modifier = Modifier) {
  var draft by remember { mutableStateOf(TextFieldValue(text, TextRange(0, text.length))) }
  val focus = remember { FocusRequester() }
  var focused by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { focus.requestFocus() }
  OutlinedTextField(
    value = draft,
    onValueChange = { draft = it },
    singleLine = true,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { onEdited(draft.text) }),
    modifier =
      modifier.focusRequester(focus).onFocusChanged {
        if (focused && !it.isFocused) onEdited(draft.text)
        focused = it.isFocused
      },
  )
}

/**
 * Add item, in a bar at the bottom as in the mockup: the input and an outlined Add. The keyboard's Done adds too, and
 * the box stays ready for the next.
 */
@Composable
private fun AddItem(onAdd: (String) -> Unit) {
  var text by rememberSaveable { mutableStateOf("") }
  val add = {
    if (text.isNotBlank()) {
      onAdd(text)
      text = ""
    }
  }
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth().background(colors.background).navigationBarsPadding().imePadding()) {
    HorizontalDivider(color = colors.rule)
    Row(Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      WaypointField(
        value = text,
        onValueChange = { text = it },
        placeholder = Lists.ADD_ITEM,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { add() }),
        modifier = Modifier.weight(1f).semantics { contentDescription = Lists.ADD_ITEM }.testTag(ListsTags.ADD_ITEM),
      )
      SecondaryButton(Lists.ADD, onClick = add, enabled = text.isNotBlank(), modifier = Modifier.padding(start = 8.dp))
    }
  }
}
