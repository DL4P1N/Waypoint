package io.github.dl4p1n.waypoint.nav

import kotlin.math.floor

/**
 * The bottom bar's numbers and sums, the same on both phones. At rest the bar shows only its icons, sitting
 * [REST_DROP_DP] lower than when lifted. The item that becomes highlighted (by a tap, a finger dragged along the bar,
 * or a swipe between pages) lifts its icon over [LIFT_MS] and fades its label in over [LABEL_FADE_MS]; [LABEL_HOLD_MS]
 * after the last change the label fades and the icon settles. One underline, [LINE_WIDTH] of a slot wide, glides
 * under the highlighted item: with the finger, with the swipe, or over [GLIDE_MS] after a tap.
 *
 * A bar position is a fractional slot: 0 is under the first item, 1 under the second, 1.5 halfway between them.
 */
object BarGlide {
  /** How long an icon takes to lift or settle. */
  const val LIFT_MS = 200

  /** How long a label takes to fade in or out. */
  const val LABEL_FADE_MS = 180

  /** How long the underline takes to slide to a tapped item. */
  const val GLIDE_MS = 220

  /** How long a label stays after the last change before it fades. */
  const val LABEL_HOLD_MS = 1400L

  /** The underline's width, as a share of one slot. */
  const val LINE_WIDTH = 0.72f

  /** How much lower an icon sits at rest than when it's lifted over its label. */
  const val REST_DROP_DP = 8f

  /** The fractional slot under [x] on a bar [width] wide with [count] items, kept between the first and last. */
  fun slotAt(x: Float, width: Float, count: Int): Float {
    if (count <= 1 || width <= 0f) return 0f
    val slot = width / count
    return (x / slot - 0.5f).coerceIn(0f, (count - 1).toFloat())
  }

  /** The item nearest a fractional [position]; halfway goes to the later one. */
  fun nearest(position: Float, count: Int): Int {
    if (count <= 0) return 0
    return floor(position + 0.5f).toInt().coerceIn(0, count - 1)
  }

  /**
   * The bar position for a pager showing [page] moved [offsetFraction] of a page towards the next ([offsetFraction]
   * is negative towards the previous), kept on the pager's [pages].
   */
  fun pagerPosition(page: Int, offsetFraction: Float, pages: Int): Float {
    if (pages <= 0) return 0f
    return (page + offsetFraction).coerceIn(0f, (pages - 1).toFloat())
  }

  /** Where the underline is drawn for [position]: as is, or on the nearest item when motion is reduced (no glide). */
  fun shownPosition(position: Float, count: Int, reduceMotion: Boolean): Float =
    if (reduceMotion) nearest(position, count).toFloat() else position

  /** The underline's left edge for [position] on slots [slotWidth] wide: centred under that slot. */
  fun lineStart(position: Float, slotWidth: Float): Float = position * slotWidth + slotWidth * (1f - LINE_WIDTH) / 2f

  /** The underline's width on slots [slotWidth] wide. */
  fun lineWidth(slotWidth: Float): Float = slotWidth * LINE_WIDTH

  /**
   * The item whose label shows, or null for icons only. [highlighted] is the item lit now and [current] the page
   * showing. [fresh] is true while a finger is on the bar or the pages, or until [LABEL_HOLD_MS] after the last
   * change; then the label goes, except with reduced motion, where the current page's label always shows.
   */
  fun labelFor(highlighted: Int, current: Int, fresh: Boolean, reduceMotion: Boolean): Int? =
    when {
      fresh -> highlighted
      reduceMotion -> current
      else -> null
    }

  /** Whether a change [sinceChangeMs] ago still shows its label. */
  fun stillFresh(sinceChangeMs: Long): Boolean = sinceChangeMs in 0 until LABEL_HOLD_MS
}
