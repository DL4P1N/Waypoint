package io.github.dl4p1n.waypoint.look

import io.github.dl4p1n.waypoint.core.prefs.KeyValues

/**
 * How big the app's text is, picked in Settings, Look: the PC's four sizes, under its names. [scale] multiplies the
 * phone's own text size, so text someone has already made bigger in the phone's settings stays bigger. Each device
 * keeps its own pick, in the settings its colours are kept in: it doesn't sync and isn't in a backup. Widgets and
 * notifications stay the phone's size.
 */
enum class TextSize(val key: String, val label: String, val scale: Float) {
  Small("small", "Small", 0.9f),
  Normal("normal", "Normal", 1f),
  Large("large", "Large", 1.15f),
  ExtraLarge("extra_large", "Extra large", 1.3f);

  companion object {
    /** Where the pick is kept. */
    const val KEY = "text_size"

    /** The words over the choices. */
    const val LABEL = "Text size on this phone"

    /** The size kept under [key], or Normal for none or one this version doesn't know. */
    fun find(key: String?): TextSize = entries.firstOrNull { it.key == key } ?: Normal

    fun saved(prefs: KeyValues): TextSize = find(prefs.getString(KEY))

    fun save(prefs: KeyValues, size: TextSize) = prefs.putString(KEY, size.key)
  }
}
