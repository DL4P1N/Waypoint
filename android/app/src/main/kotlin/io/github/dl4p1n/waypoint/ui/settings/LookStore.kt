package io.github.dl4p1n.waypoint.ui.settings

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The accent theme picked in Settings, Look. It's saved under "theme" with the PC's name for it ("amber"), and
 * [accent] tells the app's theme at once, so the whole app recolours as soon as one is picked.
 */
class LookStore(private val prefs: SharedPreferences) {
  private val chosen = MutableStateFlow(AccentTheme.find(prefs.getString(KEY, null)))

  val accent: StateFlow<AccentTheme> = chosen.asStateFlow()

  fun setAccent(theme: AccentTheme) {
    prefs.edit().putString(KEY, theme.key).apply()
    chosen.value = theme
  }

  private val sound = MutableStateFlow(prefs.getString(SOUND_KEY, null) != "no")

  /** Play a sound with reminder cards, on unless turned off, kept under the PC's name and words ("yes" or "no"). */
  val cardSound: StateFlow<Boolean> = sound.asStateFlow()

  fun setCardSound(on: Boolean) {
    prefs.edit().putString(SOUND_KEY, if (on) "yes" else "no").apply()
    sound.value = on
  }

  private companion object {
    const val KEY = "theme"
    const val SOUND_KEY = "reminder_card_sound"
  }
}
