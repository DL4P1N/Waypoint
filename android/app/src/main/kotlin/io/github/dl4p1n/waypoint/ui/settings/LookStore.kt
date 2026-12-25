package io.github.dl4p1n.waypoint.ui.settings

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.prefs.SharedPreferencesKeyValues
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.LookSync
import io.github.dl4p1n.waypoint.look.SyncedPrefs
import io.github.dl4p1n.waypoint.look.TextSize
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The background and accent theme picked in Settings, Look. Both sync with the PC and the iPhone as the synced
 * preferences "theme" (the accent's name, "amber") and "theme_background" ("sepia"), with a copy kept in [local] under
 * "theme" and "look_background" so the app opens in its colours at once (see [LookSync], which also copies a pick made
 * before the look synced across once). Black and gray when nothing is saved. [accent] and [background] tell the app's
 * theme at once, so the whole app recolours as soon as one is picked here or arrives from a sync.
 *
 * With no [synced] preferences (tests), picks stay in [local] only.
 */
class LookStore(private val local: KeyValues, synced: SyncedPrefs? = null, private val scope: CoroutineScope? = null) {
  constructor(prefs: SharedPreferences) : this(SharedPreferencesKeyValues(prefs))

  private val sync = synced?.let { LookSync(local, it) }

  private val chosen = MutableStateFlow(AccentTheme.find(local.getString(LookSync.LOCAL_ACCENT)))

  val accent: StateFlow<AccentTheme> = chosen.asStateFlow()

  private val page = MutableStateFlow(Backgrounds.find(local.getString(LookSync.LOCAL_BACKGROUND)))

  val background: StateFlow<Background> = page.asStateFlow()

  init {
    if (sync != null && scope != null) {
      scope.launch {
        runCatching {
          sync.follow { key, value ->
            if (key == LookSync.BACKGROUND) page.value = Backgrounds.find(value) else chosen.value = AccentTheme.find(value)
          }
        }
      }
    }
  }

  fun setAccent(theme: AccentTheme) {
    pick(LookSync.ACCENT, theme.key)
    chosen.value = theme
  }

  fun setBackground(background: Background) {
    pick(LookSync.BACKGROUND, background.name)
    page.value = background
  }

  private fun pick(key: String, value: String) {
    local.putString(LookSync.localKey(key), value)
    if (sync != null) scope?.launch { runCatching { sync.send(key, value) } }
  }

  private val size = MutableStateFlow(TextSize.saved(local))

  /** How big text is on this phone, beside the phone's own text size. Never synced. */
  val textSize: StateFlow<TextSize> = size.asStateFlow()

  fun setTextSize(picked: TextSize) {
    TextSize.save(local, picked)
    size.value = picked
  }

  private val sound = MutableStateFlow(local.getString(SOUND_KEY) != "no")

  /** Play a sound with reminder cards, on unless turned off, kept under the PC's name and words ("yes" or "no"). */
  val cardSound: StateFlow<Boolean> = sound.asStateFlow()

  fun setCardSound(on: Boolean) {
    local.putString(SOUND_KEY, if (on) "yes" else "no")
    sound.value = on
  }

  companion object {
    /** The saved background, read straight from [prefs] (one cached read, no database), black when nothing is saved. */
    fun savedBackground(prefs: SharedPreferences): Background = Backgrounds.find(prefs.getString(LookSync.LOCAL_BACKGROUND, null))

    private const val SOUND_KEY = "reminder_card_sound"
  }
}
