package io.github.dl4p1n.waypoint.composeapp.theme

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.look.Accent
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The background and accent picked in Settings, Look, kept in [prefs] under Android's keys: "look_background" with
 * the background's name ("sepia") and "theme" with the accent's ("amber"). Black and gray when nothing is saved.
 * [WaypointTheme] watches both, so a pick recolours the app at once. [shown] is a test launch's background
 * (`-waypointBackground`), used for this run without being saved, so the next launch is as it was.
 */
class LookChoice(private val prefs: KeyValues, shown: Background? = null) {
  private val page = MutableStateFlow(shown ?: Backgrounds.find(prefs.getString(BACKGROUND)))
  private val chosen = MutableStateFlow(Accent.find(prefs.getString(ACCENT)))

  val background: StateFlow<Background> = page.asStateFlow()
  val accent: StateFlow<Accent> = chosen.asStateFlow()

  fun setBackground(background: Background) {
    prefs.putString(BACKGROUND, background.name)
    page.value = background
  }

  fun setAccent(accent: Accent) {
    prefs.putString(ACCENT, accent.key)
    chosen.value = accent
  }

  companion object {
    const val BACKGROUND = "look_background"
    const val ACCENT = "theme"
  }
}
