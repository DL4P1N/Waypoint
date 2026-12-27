package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * Sheets and dialogs, drawn inside the page rather than in a window of their own, as More's sheet is: a scrim that
 * fades in over the page and closes it when tapped, and the panel coming in calmly (a sheet sliding up from the
 * bottom, as More's does; a dialog fading up from 98% of its size). Square, the surface, a 1 dp rule frame, no shadow.
 *
 * Each is a BoxScope function: put it last in the screen's root Box, so it draws over the page. The page area
 * already sits inside the iPhone's safe area (WaypointApp pads the top and sides and keeps the home indicator's or
 * the keyboard's room under the bar), so these don't pad again; a dialog scrolls when the keyboard leaves it short.
 *
 * The keyed forms take what the overlay is about (`value: T?`, such as the row a menu is for): null closes it, and
 * the last value stays on show while it fades out, so a closing dialog never draws empty. A closing overlay takes no
 * taps, so a second tap on Save can't save twice.
 */

/**
 * How many sheets and dialogs are open over the page. While any is, Home, To do, Week and Budget don't swipe
 * sideways, so a swipe on a sheet never turns the page under it.
 */
class OverlayCount {
  var open by mutableIntStateOf(0)
    internal set
}

/** The app's overlay count, kept by WaypointApp. */
val LocalOverlayCount = staticCompositionLocalOf { OverlayCount() }

/** What a scrim says to VoiceOver: a tap on it closes the overlay. */
const val CLOSE_LABEL = "Close"

/** A menu or form at the bottom of the page, sliding up over the scrim, for as long as [value] isn't null. */
@Composable
fun <T : Any> BoxScope.BottomSheet(
  value: T?,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  heading: ((T) -> String?)? = null,
  closeLabel: String = CLOSE_LABEL,
  content: @Composable ColumnScope.(T) -> Unit,
) {
  OverlayLayer(
    value = value,
    onClose = onClose,
    closeLabel = closeLabel,
    alignment = Alignment.BottomCenter,
    enter = slideInVertically(Motion.calm(Motion.LONG)) { it } + fadeIn(Motion.calm(Motion.MEDIUM)),
    exit = slideOutVertically(Motion.calm(Motion.MEDIUM)) { it } + fadeOut(Motion.calm(Motion.SHORT)),
  ) { shown ->
    val colors = WaypointTheme.colors
    Column(
      modifier.fillMaxWidth().heightIn(max = 640.dp).blockTaps().background(colors.surface).border(1.dp, colors.rule).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)
    ) {
      heading?.invoke(shown)?.let { words -> Changing(words) { SheetHeading(it) } }
      content(shown)
    }
  }
}

/** [BottomSheet] while [open]. */
@Composable
fun BoxScope.BottomSheet(
  open: Boolean,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  heading: String? = null,
  closeLabel: String = CLOSE_LABEL,
  content: @Composable ColumnScope.() -> Unit,
) {
  BottomSheet(if (open) Unit else null, onClose, modifier, heading?.let { h -> { _: Unit -> h } }, closeLabel) { content() }
}

/**
 * A form in the middle of the page over the scrim, as the Android app's dialogs: an optional Light [heading], then
 * its parts 16 dp apart, at most 400 dp wide and 24 dp in from the sides. End it with [DialogButtons].
 */
@Composable
fun <T : Any> BoxScope.CenterDialog(
  value: T?,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  heading: ((T) -> String?)? = null,
  closeLabel: String = CLOSE_LABEL,
  content: @Composable ColumnScope.(T) -> Unit,
) {
  OverlayLayer(
    value = value,
    onClose = onClose,
    closeLabel = closeLabel,
    alignment = Alignment.Center,
    enter = dialogEnter(settlePx()),
    exit = dialogExit(),
  ) { shown ->
    val colors = WaypointTheme.colors
    Column(
      modifier
        .padding(horizontal = 24.dp, vertical = 16.dp)
        .widthIn(max = 400.dp)
        .fillMaxWidth()
        .blockTaps()
        .background(colors.surface)
        .border(1.dp, colors.rule)
        .verticalScroll(rememberScrollState())
        .padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      heading?.invoke(shown)?.let { Words(it, WaypointTheme.type.headline, Modifier.semantics { heading() }) }
      content(shown)
    }
  }
}

/** [CenterDialog] while [open]. */
@Composable
fun BoxScope.CenterDialog(
  open: Boolean,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  heading: String? = null,
  closeLabel: String = CLOSE_LABEL,
  content: @Composable ColumnScope.() -> Unit,
) {
  CenterDialog(if (open) Unit else null, onClose, modifier, heading?.let { h -> { _: Unit -> h } }, closeLabel) { content() }
}

/**
 * A dialog's or form's buttons, as the PC lays them out: at the end, [dismiss] outlined and then the main action
 * filled. [outlined] draws the action outlined too, for a form on a page that already has its one filled button.
 */
@Composable
fun DialogButtons(
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  dismiss: String = "Cancel",
  confirmEnabled: Boolean = true,
  outlined: Boolean = false,
) {
  Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
    OutlinedButton(dismiss, onDismiss)
    if (outlined || !confirmEnabled) OutlinedButton(confirm, onConfirm, enabled = confirmEnabled) else PrimaryButton(confirm, onConfirm)
  }
}

/** A sheet's heading, in secondary words, as on To do's and Notes' menus. */
@Composable
fun SheetHeading(text: String, modifier: Modifier = Modifier) {
  Words(
    text,
    WaypointTheme.type.bodyMedium,
    modifier.fillMaxWidth().padding(horizontal = PageMargins.Start, vertical = 10.dp).semantics { heading() },
    color = WaypointTheme.colors.secondaryText,
  )
}

/**
 * Keeps a tap on a panel from falling through to the scrim (or the page) behind it, without making the panel one
 * VoiceOver element, as a clickable would. A tap on the panel beside a box it holds puts the keyboard away, as a tap
 * on the page does (WaypointApp), since the panel keeps this tap from reaching the page.
 */
fun Modifier.blockTaps(): Modifier = composed {
  val focus = LocalFocusManager.current
  pointerInput(focus) { detectTapGestures { focus.clearFocus() } }
}

/**
 * The scrim behind a sheet or form: a tap on it closes what's over it. VoiceOver reads it as a button named [label]
 * ("Close"), so it's never an unnamed button the size of the screen.
 */
fun Modifier.scrimCloses(onClose: () -> Unit, label: String = "Close"): Modifier =
  clickable(onClickLabel = label, role = Role.Button, onClick = onClose).semantics { contentDescription = label }

@Composable
private fun <T : Any> BoxScope.OverlayLayer(
  value: T?,
  onClose: () -> Unit,
  closeLabel: String,
  alignment: Alignment,
  enter: EnterTransition,
  exit: ExitTransition,
  panel: @Composable (T) -> Unit,
) {
  // Not state: it only changes along with value, which already recomposes this.
  val kept = remember { KeptValue<T>() }
  if (value != null) kept.value = value
  val open = value != null
  if (open) {
    val count = LocalOverlayCount.current
    DisposableEffect(count) {
      count.open++
      onDispose { count.open-- }
    }
  }
  // The left-edge swipe, and VoiceOver's two-finger scrub, close it as a tap on the scrim does.
  GoesBack(enabled = open, onBack = onClose)
  // VoiceOver reads what's open before the page it's over, and the panel before the scrim's Close.
  Box(Modifier.matchParentSize().then(if (open) Modifier.semantics { isTraversalGroup = true; traversalIndex = -1f } else Modifier)) {
    AnimatedVisibility(open, Modifier.fillMaxSize().ignoringTaps(!open), enter = fadeIn(Motion.calm(Motion.MEDIUM)), exit = fadeOut(Motion.calm(Motion.MEDIUM))) {
      Box(
        Modifier.fillMaxSize()
          .background(WaypointTheme.colors.scrim)
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
          .semantics { contentDescription = closeLabel }
      )
    }
    AnimatedVisibility(open, Modifier.align(alignment).ignoringTaps(!open).semantics { isTraversalGroup = true; traversalIndex = -1f }, enter = enter, exit = exit) {
      kept.value?.let { panel(it) }
    }
  }
}

/**
 * Going back the iPhone's ways while [enabled]: a swipe in from the left edge, and VoiceOver's two-finger scrub, do
 * [onBack]. Compose only listens for either while something asks for them. The last one asked for wins, so a sheet
 * open over a page with a back button closes first.
 */
@Composable
fun GoesBack(enabled: Boolean = true, onBack: () -> Unit) {
  LocalBackWay.current(enabled, onBack)
}

/**
 * What [GoesBack] asks: Compose's back handler, which only the iPhone's side of the app can reach, so
 * MainViewController gives it. Without one, nothing listens.
 */
val LocalBackWay = staticCompositionLocalOf<@Composable (enabled: Boolean, onBack: () -> Unit) -> Unit> { { _, _ -> } }

private class KeptValue<T : Any> {
  var value: T? = null
}
