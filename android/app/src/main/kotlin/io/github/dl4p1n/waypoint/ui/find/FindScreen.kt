package io.github.dl4p1n.waypoint.ui.find

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dl4p1n.waypoint.Edit
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.find.FindAnywhere
import io.github.dl4p1n.waypoint.core.find.FoundTarget
import io.github.dl4p1n.waypoint.core.find.FoundThing
import io.github.dl4p1n.waypoint.data.FindRepository
import io.github.dl4p1n.waypoint.ui.budget.BudgetPurchase
import io.github.dl4p1n.waypoint.ui.common.AppNav
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.common.SectionHeading
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.history.HistoryFound
import io.github.dl4p1n.waypoint.ui.lists.OpenList
import io.github.dl4p1n.waypoint.ui.notes.NoteEditor
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/** Test tags, so UI tests find Find anywhere's parts the way TalkBack does. */
object FindTags {
  const val BOX = "find-box"
  const val HINT = "find-hint"

  fun result(index: Int) = "find-result-$index"
}

/** Find anywhere, wired to the app's data. A found thing opens over it, so Back comes back to the search. */
@Composable
fun FindScreen() {
  val app = WaypointApp.of(LocalContext.current)
  val find = viewModel { FindViewModel(FindRepository(app.database, app.lists, budget = app.budget)::read, hasBudget = true) }
  val nav = LocalAppNav.current
  FindRoute(find, onOpen = { openFound(nav, it) })
}

/** Shows a found thing on its page, as the PC does: an item in Edit, its list, the note, History searched for it, or a purchase on Budget. */
fun openFound(nav: AppNav?, thing: FoundThing) {
  when (val target = thing.target) {
    is FoundTarget.TodoItem -> nav?.open(Edit(target.itemId))
    is FoundTarget.ListEntry -> nav?.open(OpenList(target.listId))
    is FoundTarget.Note -> nav?.open(NoteEditor(target.noteId))
    is FoundTarget.HistoryEntry -> nav?.open(HistoryFound(target.title))
    // Purchases in the purchase's month, with its category open.
    is FoundTarget.Purchase -> nav?.open(BudgetPurchase(target.id))
  }
}

/**
 * One box that looks through every page at once, as the PC's FindView: results grouped by page, each with where it
 * is, and a tap opens it. The keyboard's search key opens the first one.
 */
@Composable
fun FindRoute(viewModel: FindViewModel, onOpen: (FoundThing) -> Unit) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val colors = WaypointTheme.colors
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }

  PageScaffold(title = FindAnywhere.TITLE) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      WaypointField(
        value = state.text,
        onValueChange = viewModel::type,
        placeholder = FindAnywhere.boxHint(viewModel.hasBudget),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { viewModel.first(onOpen) }),
        trailingIcon =
          if (state.text.isNotEmpty()) {
            {
              IconButton(onClick = { viewModel.type("") }, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.secondaryText)) {
                Icon(painterResource(R.drawable.ic_dismiss), contentDescription = "Clear search", modifier = Modifier.size(20.dp))
              }
            }
          } else {
            null
          },
        modifier =
          Modifier.fillMaxWidth()
            .padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp)
            .focusRequester(focus)
            .semantics { contentDescription = FindAnywhere.TITLE }
            .testTag(FindTags.BOX),
      )
      Text(
        state.hint,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.secondaryText,
        modifier =
          Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp, bottom = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(FindTags.HINT),
      )
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        state.found.withIndex().groupBy { it.value.page }.forEach { (page, things) ->
          item(key = "page-${page.name}") { SectionHeading(page.label) }
          items(things, key = { "${it.value.page}-${it.value.target}-${it.index}" }) { (index, thing) -> FoundRow(thing, FindTags.result(index)) { onOpen(thing) } }
        }
      }
    }
  }
}

/** A found thing: its title, and under it where on the page it is. The whole row opens it. */
@Composable
private fun FoundRow(thing: FoundThing, tag: String, onClick: () -> Unit) {
  val colors = WaypointTheme.colors
  Column(
    Modifier.testTag(tag)
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .clickable(onClickLabel = "Open", role = Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) {}
      .padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 8.dp),
    verticalArrangement = Arrangement.Center,
  ) {
    Text(thing.title, style = MaterialTheme.typography.bodyLarge, color = colors.text)
    if (thing.detail.isNotEmpty()) Text(thing.detail, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(top = 1.dp))
  }
}
