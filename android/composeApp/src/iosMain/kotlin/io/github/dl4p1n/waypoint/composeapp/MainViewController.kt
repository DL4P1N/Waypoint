package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import io.github.dl4p1n.waypoint.composeapp.ui.LocalBackWay
import io.github.dl4p1n.waypoint.composeapp.ui.LocalReduceMotion
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification
import platform.UIKit.UIColor
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController

/** A look's 0xAARRGGBB colour as UIKit's, opaque. */
private fun uiColor(argb: Long): UIColor =
  UIColor(red = ((argb shr 16) and 0xFF) / 255.0, green = ((argb shr 8) and 0xFF) / 255.0, blue = (argb and 0xFF) / 255.0, alpha = 1.0)

/**
 * Starts the app before its screen: the database, the notification buttons and the background refresh (see
 * [WaypointPhone]). Swift calls this as `MainViewControllerKt.startWaypoint()` from the app's init, so a button on a
 * notification is handled even when it wakes the app in the background with no screen.
 */
@Suppress("unused")
fun startWaypoint() {
  WaypointPhone.get()
  StartupSteps.step("started; waiting for the screen")
}

/**
 * The left-edge swipe and VoiceOver's scrub go back (GoesBack): Compose listens for them while its back handler is
 * asked for. It's the one this version of Compose has in reach here; its newer name is in a library the app doesn't
 * take.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Suppress("DEPRECATION")
private val composeBackWay: @Composable (Boolean, () -> Unit) -> Unit = { enabled, onBack -> BackHandler(enabled = enabled, onBack = onBack) }

/**
 * The iPhone app's root screen. Swift calls this as `MainViewControllerKt.MainViewController()`. It shows the pages
 * over the one [WaypointPhone], which keeps the database and the pages' models (To do, Week, Lists, Notes, Waiting on,
 * History, Find, Bedtime, Budget) for as long as the app runs. Budget's bank file import opens the iPhone's document
 * picker over this screen ([DocumentStatementPicker]).
 */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController {
  val phone = WaypointPhone.get()
  StartupSteps.step("making the screen")
  val launch = phone.launch
  Motion.reduced = UIAccessibilityIsReduceMotionEnabled()
  var screen: UIViewController? = null
  val picker = DocumentStatementPicker { screen }
  // Settings' Backup opens its pickers over this screen too.
  phone.pickerHost = { screen }
  // The screens make room for the keyboard themselves (WindowInsets.safeDrawing includes it), so Compose isn't to
  // slide the whole view up as well.
  return ComposeUIViewController(configure = { onFocusBehavior = OnFocusBehavior.DoNothing }) {
    LaunchedEffect(Unit) {
      StartupSteps.step("first composition done")
      withFrameNanos {}
      StartupSteps.step("first frame")
    }
    phone.settings.look?.let { look ->
      val background by look.background.collectAsState()
      // The status bar's words follow the picked background: light on a dark page, dark on Light and Sepia, whatever
      // the phone's own appearance. The window is there once the first frame is drawn.
      LaunchedEffect(background) {
        withFrameNanos {}
        val style = if (background.dark) UIUserInterfaceStyle.UIUserInterfaceStyleDark else UIUserInterfaceStyle.UIUserInterfaceStyleLight
        screen?.overrideUserInterfaceStyle = style
        screen?.view?.window?.overrideUserInterfaceStyle = style
        screen?.view?.window?.rootViewController?.setNeedsStatusBarAppearanceUpdate()
      }
    }
    // Settings > Accessibility > Motion > Reduce Motion: nothing moves (Motion.reduced), and the bottom bar switches
    // instead of gliding. Followed as it changes, so turning it on while the app is open takes effect at once.
    DisposableEffect(Unit) {
      val observer =
        NSNotificationCenter.defaultCenter.addObserverForName(UIAccessibilityReduceMotionStatusDidChangeNotification, `object` = null, queue = NSOperationQueue.mainQueue) { _ ->
          Motion.reduced = UIAccessibilityIsReduceMotionEnabled()
        }
      onDispose { NSNotificationCenter.defaultCenter.removeObserver(observer) }
    }
    CompositionLocalProvider(LocalReduceMotion provides Motion.reduced, LocalBackWay provides composeBackWay) {
      WaypointApp(
        phone.todo,
        phone.lists,
        phone.notes,
        phone.waiting,
        phone.history,
        phone.find,
        phone.week,
        phone.budget,
        phone.prefs,
        startPage = launch.startPage,
        startWithMore = launch.more,
        openList = launch.list,
        bedtime = phone.bedtime,
        permission = phone.permission,
        pageRequests = phone.pages,
        settings = phone.settings,
        statementPicker = picker,
        corrections = phone.corrections,
        commitments = phone::commitmentsFrom,
        spots = phone.spots,
        sessions = phone.sessions,
        suggestion = phone.suggestion,
      )
    }
  }.also {
    screen = it
    // Until the first frame is drawn the view shows the picked background, not white.
    phone.settings.look?.let { look -> it.view.backgroundColor = uiColor(look.background.value.background) }
  }
}
