package io.github.dl4p1n.waypoint.composeapp.theme

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.look.Accent
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.LookSync
import io.github.dl4p1n.waypoint.look.SyncedPrefs
import io.github.dl4p1n.waypoint.look.TextSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The background and accent picked in Settings, Look. Both sync with the PC and Android as the synced preferences
 * "theme_background" (the background's name, "sepia") and "theme" (the accent's, "amber"), with a copy in [prefs]
 * under Android's keys, "look_background" and "theme", so the app opens in its colours at once ([LookSync], which
 * also copies a pick made before the look synced across once). Black and gray when nothing is saved. [WaypointTheme]
 * watches both, so a pick here or one arriving from a sync recolours the app at once. [shown] is a test launch's
 * background (`-waypointBackground`), used for this run without being saved, so the next launch is as it was.
 *
 * With no [synced] preferences (tests), picks stay in [prefs] only.
 */
class LookChoice(private val prefs: KeyValues, shown: Background? = null, synced: SyncedPrefs? = null, private val scope: CoroutineScope? = null) {
  private val sync = synced?.let { LookSync(prefs, it) }
  private val page = MutableStateFlow(shown ?: Backgrounds.find(prefs.getString(BACKGROUND)))
  private val chosen = MutableStateFlow(Accent.find(prefs.getString(ACCENT)))

  val background: StateFlow<Background> = page.asStateFlow()
  val accent: StateFlow<Accent> = chosen.asStateFlow()

  init {
    if (sync != null && scope != null) {
      scope.launch {
        runCatching {
          sync.follow { key, value ->
            if (key == LookSync.BACKGROUND) page.value = Backgrounds.find(value) else chosen.value = Accent.find(value)
          }
        }
      }
    }
  }

  fun setBackground(background: Background) {
    pick(LookSync.BACKGROUND, background.name)
    page.value = background
  }

  fun setAccent(accent: Accent) {
    pick(LookSync.ACCENT, accent.key)
    chosen.value = accent
  }

  private val size = MutableStateFlow(TextSize.saved(prefs))

  /** How big text is on this phone, beside the iPhone's own text size. Never synced. */
  val textSize: StateFlow<TextSize> = size.asStateFlow()

  fun setTextSize(picked: TextSize) {
    TextSize.save(prefs, picked)
    size.value = picked
  }

  private fun pick(key: String, value: String) {
    prefs.putString(LookSync.localKey(key), value)
    if (sync != null) scope?.launch { runCatching { sync.send(key, value) } }
  }

  companion object {
    const val BACKGROUND = LookSync.LOCAL_BACKGROUND
    const val ACCENT = LookSync.LOCAL_ACCENT
  }
}
