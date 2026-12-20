package io.github.dl4p1n.waypoint.nav

/**
 * Keeps the picked chip of a sideways row in view by moving the row alone. Compose's own "bring into view" asks every
 * scroller above it too, and the pager of the bar's pages answered by turning to the page the row is on.
 */
object ChipRow {
  /**
   * Where to scroll the row so the chip from [start] to [end] shows whole, with [margin] beside it, or null when it
   * does already. All in pixels along the row; [viewport] is the width on screen and [max] how far the row scrolls.
   */
  fun scrollTo(start: Int, end: Int, margin: Int, scroll: Int, viewport: Int, max: Int): Int? {
    if (viewport <= 0) return null
    val target =
      when {
        start - margin < scroll -> start - margin
        end + margin > scroll + viewport -> end + margin - viewport
        else -> return null
      }
    return target.coerceIn(0, max).takeIf { it != scroll }
  }
}
