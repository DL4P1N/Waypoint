package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/** What a page can ask of the app's navigation. The shell provides it; previews and tests may leave it out. */
interface AppNav {
  /** Opens a screen over the current page, such as Edit(itemId). Back closes it. */
  fun open(key: NavKey)

  /** Closes the screen on top. */
  fun back()

  /** Switches to another page, such as Route.History. Back from any page goes to To do. */
  fun goTo(page: NavKey)

  /** Opens the list of pages. */
  fun openPageList()
}

/** The app's navigation, or null outside the shell (a test that shows one screen on its own). */
val LocalAppNav = staticCompositionLocalOf<AppNav?> { null }

object PageTags {
  const val PAGE_LIST_BUTTON = "page-list-button"
  const val TITLE = "page-title"
}

/**
 * The top of every page: the square button for the page list (when there's a shell), the page's title in the Light
 * style, any [actions] at the end, and a 1 dp rule under it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageTopBar(title: String, actions: @Composable RowScope.() -> Unit = {}, navigationIcon: (@Composable () -> Unit)? = null) {
  val colors = WaypointTheme.colors
  val nav = LocalAppNav.current
  Column {
    TopAppBar(
      title = { PageTitle(title, Modifier.testTag(PageTags.TITLE)) },
      navigationIcon = {
        when {
          navigationIcon != null -> navigationIcon()
          nav != null -> PageListButton(Modifier.padding(start = PageMargins.Start - 4.dp, end = 4.dp))
          else -> Spacer(Modifier.width(4.dp))
        }
      },
      actions = actions,
      colors =
        TopAppBarDefaults.topAppBarColors(
          containerColor = colors.background,
          scrolledContainerColor = colors.background,
          titleContentColor = colors.text,
          navigationIconContentColor = colors.text,
          actionIconContentColor = colors.text,
        ),
    )
    HorizontalDivider(color = colors.rule)
  }
}

/** The square ☰ button that opens the page list, as at the top left of every page. */
@Composable
fun PageListButton(modifier: Modifier = Modifier) {
  val nav = LocalAppNav.current ?: return
  SquareButton(onClick = nav::openPageList, icon = R.drawable.ic_menu, description = "Pages", modifier = modifier.testTag(PageTags.PAGE_LIST_BUTTON))
}

/** The square ← button that goes back a step. */
@Composable
fun BackButton(description: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null) {
  val nav = LocalAppNav.current
  SquareButton(onClick = { onBack?.invoke() ?: nav?.back() }, icon = R.drawable.ic_back, description = description, modifier = modifier)
}

/**
 * A page's frame: [PageTopBar], the Undo bar host, an optional [bottomBar] (such as a capture box), and the content.
 * Use it for every page so they all line up with the PC look.
 */
@Composable
fun PageScaffold(
  title: String,
  modifier: Modifier = Modifier,
  actions: @Composable RowScope.() -> Unit = {},
  snackbarHost: SnackbarHostState = remember { SnackbarHostState() },
  bottomBar: @Composable () -> Unit = {},
  content: @Composable (PaddingValues) -> Unit,
) {
  Scaffold(
    modifier = modifier,
    topBar = { PageTopBar(title, actions) },
    bottomBar = bottomBar,
    snackbarHost = { UndoBarHost(snackbarHost) },
    containerColor = WaypointTheme.colors.background,
    contentColor = WaypointTheme.colors.text,
    content = content,
  )
}

/** A page with nothing on it yet: the quiet line in the middle. */
@Composable
fun EmptyPage(padding: PaddingValues, text: String = Messages.NOTHING_YET) {
  Box(
    Modifier.fillMaxSize().padding(padding).padding(32.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text,
      style = MaterialTheme.typography.titleSmall,
      color = WaypointTheme.colors.secondaryText,
      textAlign = TextAlign.Center,
    )
  }
}
