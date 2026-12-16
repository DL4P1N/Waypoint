package io.github.dl4p1n.waypoint.ui.settings

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The background and accent theme picked in Settings, Look. The accent is saved under "theme" with the PC's name for
 * it ("amber") and the background under "look_background" with its name ("sepia"), black when nothing is saved.
 * [accent] and [background] tell the app's theme at once, so the whole app recolours as soon as one is picked.
 */
class LookStore(private val prefs: SharedPreferences) {
  private val chosen = MutableStateFlow(AccentTheme.find(prefs.getString(KEY, null)))

  val accent: StateFlow<AccentTheme> = chosen.asStateFlow()

  fun setAccent(theme: AccentTheme) {
    prefs.edit().putString(KEY, theme.key).apply()
    chosen.value = theme
  }

  private val page = MutableStateFlow(savedBackground(prefs))

  val background: StateFlow<Background> = page.asStateFlow()

  fun setBackground(background: Background) {
    prefs.edit().putString(BACKGROUND_KEY, background.name).apply()
    page.value = background
  }

  private val sound = MutableStateFlow(prefs.getString(SOUND_KEY, null) != "no")

  /** Play a sound with reminder cards, on unless turned off, kept under the PC's name and words ("yes" or "no"). */
  val cardSound: StateFlow<Boolean> = sound.asStateFlow()

  fun setCardSound(on: Boolean) {
    prefs.edit().putString(SOUND_KEY, if (on) "yes" else "no").apply()
    sound.value = on
  }

  companion object {
    /** The saved background, read straight from [prefs] (one cached read, no database), black when nothing is saved. */
    fun savedBackground(prefs: SharedPreferences): Background = Backgrounds.find(prefs.getString(BACKGROUND_KEY, null))

    private const val KEY = "theme"
    private const val BACKGROUND_KEY = "look_background"
    private const val SOUND_KEY = "reminder_card_sound"
  }
}
