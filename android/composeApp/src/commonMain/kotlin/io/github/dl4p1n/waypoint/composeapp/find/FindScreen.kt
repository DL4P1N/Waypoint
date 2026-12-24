package io.github.dl4p1n.waypoint.composeapp.find

import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.BackTopBar
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.RowEnd
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.find.FindAnywhere
import io.github.dl4p1n.waypoint.find.FoundThing
import io.github.dl4p1n.waypoint.todo.TodoModel

/**
 * Find anywhere on the iPhone, as the Android app's and the PC's FindView: one box that looks through To do, Lists,
 * Notes and History at once, the results grouped by page, each a panel row with where it is under its title, and a
 * tap opens it ([onOpen]: a To do item's Edit form, the list, the note, or History searched for it). The keyboard's search key opens the
 * first one. Purchases are searched too, read from the phone's Budget. The logic is the shared FindAnywhere and
 * FindStore, through [FindModel]. With [todo], what the Edit form did to an item found here is said at the bottom,
 * with Undo, and the results are looked up again. The keyboard is up as the page opens and the bottom bar away with
 * it, so the top bar has ← to the page Find was opened from ([backTo], [onBack]).
 */
@Composable
fun FindScreen(
  model: FindModel,
  topBar: PageBar,
  onOpen: (FoundThing) -> Unit,
  focusBox: Boolean = true,
  todo: TodoModel? = null,
  backTo: String? = null,
  onBack: () -> Unit = {},
) {
  val state by model.state.collectAsState()
  val colors = WaypointTheme.colors
  val focus = remember { FocusRequester() }
  val keyboard = LocalFocusManager.current
  LaunchedEffect(model) {
    // Back from a found thing, the same words are searched again, so what changed meanwhile shows as it is now.
    model.refresh()
    if (focusBox && state.text.isEmpty()) focus.requestFocus()
  }

  // To do's bar as Find opened is about something done there, so only a newer one shows.
  val bar = todo?.state?.collectAsState()?.value?.bar
  val barAtOpen = remember { bar }
  LaunchedEffect(bar) { if (bar !== barAtOpen) model.refresh() }

  Column(Modifier.fillMaxSize().background(colors.background)) {
    if (backTo != null) {
      BackTopBar(backTo, onBack = {
        keyboard.clearFocus()
        onBack()
      })
    } else {
      topBar(Page.Find.label) {}
    }
    PageTitle(FindAnywhere.TITLE)
    Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Input(
        state.text,
        model::type,
        Modifier.weight(1f).focusRequester(focus),
        hint = FindAnywhere.boxHint(model.hasBudget),
        description = FindAnywhere.TITLE,
        imeAction = ImeAction.Search,
        onAction = { model.first(onOpen) },
      )
      Reveal(state.text.isNotEmpty(), sideways = true) { LinkButton("✕", { model.type("") }, Modifier.padding(start = 4.dp), description = "Clear search") }
    }
    Words(
      state.hint,
      WaypointTheme.type.bodyMedium,
      Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
      color = colors.secondaryText,
    )
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
      state.found.withIndex().groupBy { it.value.page }.forEach { (page, things) ->
        item(key = "page-${page.name}") { Box(calmItem()) { GroupHeading(page.label) } }
        things.forEachIndexed { at, (index, thing) ->
          item(key = "found-${page.name}-${thing.target}-$index") {
            PanelRow(last = at == things.lastIndex, modifier = calmItem(), onClick = { onOpen(thing) }, onClickLabel = "Open") {
              TitleAndDetail(thing.title, thing.detail, Modifier.padding(vertical = 2.dp), maxLines = 2)
              RowEnd(null, opens = true)
            }
          }
        }
      }
    }
    Appearing(bar?.takeIf { it !== barAtOpen }) { shown ->
      UndoBar(shown.text, showUndo = shown.undo != null, onUndo = { todo?.undo() }, onClose = { todo?.closeBar() })
    }
  }
}
