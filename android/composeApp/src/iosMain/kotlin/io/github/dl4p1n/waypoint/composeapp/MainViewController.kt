package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** The iPhone app's root screen. Swift calls this as `MainViewControllerKt.MainViewController()`. */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController = ComposeUIViewController { WaypointApp(statusLine = "iPhone build works") }
