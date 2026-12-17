package io.github.dl4p1n.waypoint.look

/**
 * The motion rules in numbers (docs/design/look.md, Motion), the same as the PC's Motion.cs: everything eases out
 * over 120 to 250 ms and nothing bounces. With the system's reduced motion on, nothing moves ([millis] is 0).
 */
object CalmMotion {
  /** The shortest anything takes. */
  const val MIN_MS = 120

  /** The longest anything takes. */
  const val MAX_MS = 250

  /** A press fill fading in. */
  const val PRESS_IN_MS = 120

  /** A press fill fading out once the finger lifts. */
  const val PRESS_OUT_MS = 200

  /** Something going: a fade out, or a small change such as a colour or a tick. */
  const val QUICK_MS = 150

  /** A row coming in or folding away, a card lifting in, a chevron turning, a dialog fading up. */
  const val ROW_MS = 180

  /** A crossfade, or a bar or section opening. */
  const val FADE_MS = 200

  /** A page coming in. */
  const val PAGE_MS = 240

  /** A page sliding over another, or a sheet sliding up from the bottom. */
  const val SLIDE_MS = 250

  /** How far a page comes in from the right as it fades up, in dp. */
  const val PAGE_SLIDE_DP = 10

  /** How far a new row, card or bar settles into place as it fades in, in dp. */
  const val SETTLE_DP = 6

  /** The size a dialog starts at as it fades up. */
  const val OPEN_FROM_SCALE = 0.98f

  /** How long [ms] takes with [reduced] motion: nothing, so every change lands at once. */
  fun millis(ms: Int, reduced: Boolean): Int = if (reduced) 0 else ms

  /**
   * The rows to draw while some fold away: [now]'s keys in order, with each key of [before] that's gone put back
   * after the one it followed, so a row folds up where it was rather than jumping to the end.
   */
  fun <K> withLeaving(before: List<K>, now: List<K>): List<K> {
    val kept = now.toSet()
    val shown = now.toMutableList()
    before.forEachIndexed { at, key ->
      if (key in kept || key in shown) return@forEachIndexed
      var place = 0
      for (earlier in at - 1 downTo 0) {
        val found = shown.indexOf(before[earlier])
        if (found >= 0) {
          place = found + 1
          break
        }
      }
      shown.add(place, key)
    }
    return shown
  }
}
