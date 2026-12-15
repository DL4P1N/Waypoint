package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.lists.ListsScreen
import io.github.dl4p1n.waypoint.composeapp.notes.NotesScreen
import io.github.dl4p1n.waypoint.composeapp.todo.TodoScreen
import io.github.dl4p1n.waypoint.composeapp.ui.MenuGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoModel

/**
 * The app's pages, in the Android app's (and the PC's) order. To do, Lists and Notes are on the iPhone so far; the others show
 * "Coming soon" until their screen moves over. To add one: give it a screen in [PageContent] and set [live].
 */
enum class Page(val label: String, val live: Boolean = false) {
  Todo("To do", live = true),
  Week("Week"),
  Lists("Lists", live = true),
  Notes("Notes", live = true),
  Budget("Budget"),
  History("History"),
  Settings("Settings"),
}

/**
 * The iPhone app: the page showing, with the page list in a side sheet opened from the button at the top left of
 * every page, as on Android. [startWithPageList] opens the list at launch, [startPage] picks the page, and
 * [openList] opens that list on Lists (a test launch's screenshots).
 */
@Composable
fun WaypointApp(todo: TodoModel, lists: ListsModel, notes: NotesModel, startWithPageList: Boolean = false, startPage: Page = Page.Todo, openList: String? = null) {
  WaypointTheme {
    var page by remember { mutableStateOf(startPage) }
    var listOpen by remember { mutableStateOf(startWithPageList) }
    val colors = WaypointTheme.colors
    val todoState by todo.state.collectAsState()

    Box(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
      val topBar: @Composable (String) -> Unit = { title -> TopBar(title, onPages = { listOpen = true }) }
      when (page) {
        Page.Todo -> TodoScreen(todo, topBar)
        Page.Lists -> ListsScreen(lists, topBar, openFirst = openList)
        Page.Notes -> NotesScreen(notes, topBar)
        else -> ComingSoon(page, topBar)
      }
      if (listOpen) {
        PageList(
          current = page,
          date = todoState.topDate,
          onPick = {
            page = it
            listOpen = false
          },
          onClose = { listOpen = false },
        )
      }
    }
  }
}

/** The top of every page: the page list button, the page's title, and a 1 dp rule under it. */
@Composable
private fun TopBar(title: String, onPages: () -> Unit) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.padding(start = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onPages).semantics { contentDescription = "Pages" },
        contentAlignment = Alignment.Center,
      ) {
        MenuGlyph()
      }
      Words(title, WaypointTheme.type.titleLarge, Modifier.padding(start = 8.dp, end = 16.dp))
    }
    Rule()
  }
}

/** A page that hasn't moved to the iPhone yet. */
@Composable
private fun ComingSoon(page: Page, topBar: @Composable (String) -> Unit) {
  Column(Modifier.fillMaxSize()) {
    topBar(page.label)
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
      Words(
        "${page.label} is coming soon to the iPhone. It's on the Android app and the PC for now.",
        WaypointTheme.type.titleSmall,
        color = WaypointTheme.colors.secondaryText,
        align = TextAlign.Center,
      )
    }
  }
}

/**
 * The page list, as on Android and the PC's left column: today's date at the top, then the page names. The page
 * showing has the surface fill, a 3 dp accent bar at its start, and SemiBold; the ones still to come say so.
 */
@Composable
private fun PageList(current: Page, date: String, onPick: (Page) -> Unit, onClose: () -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)) {
    Column(
      Modifier.width(280.dp)
        .fillMaxHeight()
        .background(colors.background)
        .border(1.dp, colors.rule)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
    ) {
      Words(date, WaypointTheme.type.titleLarge, Modifier.padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 18.dp))
      Rule()
      Spacer(Modifier.height(12.dp))
      Column(Modifier.selectableGroup()) {
        Page.entries.forEach { page ->
          val picked = page == current
          Row(
            Modifier.fillMaxWidth()
              .padding(horizontal = 8.dp, vertical = 2.dp)
              .heightIn(min = 48.dp)
              .background(if (picked) colors.surface else colors.background)
              .selectable(selected = picked, role = Role.Tab, onClick = { onPick(page) }),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(Modifier.width(3.dp).height(32.dp).background(if (picked) colors.accent else colors.background))
            Words(
              page.label,
              WaypointTheme.type.bodyLarge.copy(fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal),
              Modifier.padding(start = 13.dp, end = 12.dp).weight(1f),
              color = if (page.live) colors.text else colors.secondaryText,
            )
            if (!page.live) Words("Coming soon", WaypointTheme.type.labelMedium, Modifier.padding(end = PageMargins.End), color = colors.quiet)
          }
        }
      }
    }
  }
}
