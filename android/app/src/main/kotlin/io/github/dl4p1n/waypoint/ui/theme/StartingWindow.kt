package io.github.dl4p1n.waypoint.ui.theme

import android.app.Activity
import android.os.Build
import androidx.annotation.StyleRes
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.look.Background

/**
 * The window the system draws before onCreate comes from the static theme, so it is black. On Android 13 and up the
 * system remembers a splash theme for the next cold start, so it is set to the picked background's. Below 13 there is
 * no such call: the starting window stays black for a moment and [applyBackground] colours the window in onCreate.
 */
object StartingWindow {
  /** The theme for [background]; the app's own black theme for Black and anything unknown. */
  @StyleRes
  fun styleFor(background: String): Int =
    when (background) {
      "graphite" -> R.style.Theme_Waypoint_Graphite
      "midnight" -> R.style.Theme_Waypoint_Midnight
      "light" -> R.style.Theme_Waypoint_Light
      "sepia" -> R.style.Theme_Waypoint_Sepia
      else -> R.style.Theme_Waypoint
    }

  fun apply(activity: Activity, background: Background) {
    if (Build.VERSION.SDK_INT >= 33) {
      activity.splashScreen.setSplashScreenTheme(styleFor(background.name))
    }
  }
}
