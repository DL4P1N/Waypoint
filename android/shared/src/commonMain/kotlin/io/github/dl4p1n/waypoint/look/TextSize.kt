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

  /**
   * What to multiply the phone's own text size, [phone], by: [scale], or less where the two together would pass
   * [MOST]. The iPhone's largest accessibility size is 1.8, and Extra large on top of it made text 2.34 times its
   * size, which fixed-height rows and one-line buttons cut off. The phone's own size is never made smaller by it.
   */
  fun onPhone(phone: Float): Float = if (scale <= 1f || phone * scale <= MOST) scale else maxOf(1f, MOST / phone)

  companion object {
    /** Text is at most this many times its designed size, the phone's setting and the pick here together. */
    const val MOST = 2f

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
