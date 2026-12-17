package io.github.dl4p1n.waypoint.composeapp.history

import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.DoneBox
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.RowMore
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.history.HistoryFilter
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.history.HistoryRules

/**
 * History on the iPhone, as the Android app's: what's been done, canceled, put back or gone by, newest first (the
 * PC's newest 100). The search box narrows the rows, and the views (All, Done, Canceled, Reopened, Past) pick which.
 * Unchecking a row's box puts it back on To do; its ⋯ has Reopen, Copy title and Delete, which takes it out of
 * History (and off To do) with Undo. Nothing is added here. The logic is the shared HistoryStore, through
 * [HistoryModel].
 */
@Composable
fun HistoryScreen(model: HistoryModel, topBar: PageBar) {
  val state by model.state.collectAsState()
  val search by model.searchText.collectAsState()
  val colors = WaypointTheme.colors
  var menuFor by remember { mutableStateOf<HistoryRow?>(null) }
  @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
  DisposableEffect(model) { onDispose { model.closeBar() } }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar(HistoryRules.TITLE) {}
      PageTitle(HistoryRules.title(state.filter))
      SearchBox(search, model::search)
      Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        for (view in HistoryFilter.entries) ChoiceChip(view.label, view == state.filter, { model.pick(view) })
      }
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(top = 14.dp, bottom = 24.dp)) {
        if (state.loaded && state.rows.isEmpty()) {
          item(key = "empty") { EmptyLine(HistoryRules.emptyText(state.filter, state.search), calmItem().padding(top = 0.dp)) }
        }
        itemsIndexed(state.rows, key = { _, row -> row.id }) { at, row ->
          HistoryRowView(row, last = at == state.rows.lastIndex, onReopen = { model.reopen(row) }, onMenu = { menuFor = row }, modifier = calmItem())
        }
      }
      Appearing(state.bar) { bar -> UndoBar(bar.text, showUndo = bar.undo != null, onUndo = model::undo, onClose = model::closeBar) }
    }

    ActionMenu(
      menuFor,
      onClose = { menuFor = null },
      heading = { "${it.title}, ${it.details}" },
      options = { row ->
        HistoryRules.menu(row).map { entry ->
          val delete = entry == HistoryRules.DELETE
          MenuOption(
            entry,
            {
              when (entry) {
                HistoryRules.REOPEN -> model.reopen(row)
                HistoryRules.COPY_TITLE -> {
                  clipboard.setText(AnnotatedString(row.title))
                  model.copied(row)
                }
                HistoryRules.DELETE -> model.delete(row)
              }
            },
            danger = delete,
            startsGroup = delete,
          )
        }
      },
    )
  }
}

/** History's search box, with ✕ to clear it once something's typed. */
@Composable
private fun SearchBox(text: String, onChange: (String) -> Unit) {
  Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Input(text, onChange, Modifier.weight(1f), hint = HistoryRules.SEARCH_HINT, imeAction = ImeAction.Search)
    Reveal(text.isNotEmpty(), sideways = true) { LinkButton("✕", { onChange("") }, Modifier.padding(start = 4.dp), description = "Clear search") }
  }
}

/**
 * A History row: the done box (unchecking it puts the item back; a row that can't go back has none, but keeps its
 * place so titles line up), the title in grey, struck through unless it was reopened, "Done Dec 7" under it, and ⋯.
 */
@Composable
private fun HistoryRowView(row: HistoryRow, last: Boolean, onReopen: () -> Unit, onMenu: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  PanelRow(last = last, modifier = modifier, padding = PaddingValues(start = 4.dp, end = 0.dp)) {
    Box(
      Modifier.size(44.dp).then(
        if (row.canReopen) {
          Modifier.focusOutline().toggleable(value = true, role = Role.Checkbox, onValueChange = { onReopen() }).semantics {
            contentDescription = HistoryRules.reopenName(row.title)
            stateDescription = "Done"
            onClick(label = HistoryRules.BOX_HINT) {
              onReopen()
              true
            }
          }
        } else {
          Modifier
        }
      ),
      contentAlignment = Alignment.Center,
    ) {
      if (row.canReopen) DoneBox(done = true)
    }
    TitleAndDetail(
      row.title,
      row.details,
      Modifier.padding(start = 8.dp, top = 10.dp, bottom = 10.dp),
      titleColor = colors.finished,
      strike = row.struck,
      maxLines = 3,
    )
    RowMore(HistoryRules.menuName(row), onMenu)
  }
}
