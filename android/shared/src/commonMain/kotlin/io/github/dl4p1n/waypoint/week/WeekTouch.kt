package io.github.dl4p1n.waypoint.week

/**
 * Something tappable in a day's grid, in dp from the grid's top and the day's left edge: where it's drawn ([top] to
 * [bottom]) and the width it takes taps in ([left] to [right]). [growsUp] and [growsDown] say which ways its touch area
 * may reach. [inside] is the index of a target it's drawn on top of, such as a "+N" chip in its block's bottom strip; the
 * two don't contend, as the one on top takes taps where they meet.
 */
data class TapTarget(
  val top: Float,
  val bottom: Float,
  val left: Float,
  val right: Float,
  val growsUp: Boolean = true,
  val growsDown: Boolean = true,
  val inside: Int? = null,
)

/** Where a target takes taps, in dp from the grid's top and the day's left edge. It always covers where it's drawn. */
data class TapArea(val top: Float, val bottom: Float, val left: Float, val right: Float) {
  val height: Float get() = bottom - top
  val width: Float get() = right - left
}

/** A day's touch areas: one for each drawn block, in order, and one for each "+N" chip, in order. */
data class DayTaps(val blocks: List<TapArea>, val chips: List<TapArea>)

/**
 * Touch areas for the Week grid on the phones. A short block keeps its real height on the timeline, but takes taps over
 * at least [MIN] dp where there's room, as the phones' 48dp minimum asks.
 */
object WeekTouch {
  /** The phones' smallest touch target, in dp. */
  const val MIN = 48f

  /**
   * Grows each target to at least [min] tall, evenly above and below where it can, inside [floor] to [ceiling]. A target
   * never reaches over another drawn in the same width: where two would meet, the gap between them is shared at its
   * middle, or given to the one that needs it when the other doesn't, so a tap goes to the nearer one and no strip
   * between them opens nothing.
   */
  fun spans(targets: List<TapTarget>, min: Float = MIN, floor: Float = 0f, ceiling: Float = Float.MAX_VALUE): List<TapArea> {
    val need = targets.map { maxOf(0f, min - (it.bottom - it.top)) }
    // How far each may reach on its own, before its neighbours have a say.
    val up = FloatArray(targets.size) { i -> if (targets[i].growsUp) minOf(need[i], maxOf(0f, targets[i].top - floor)) else 0f }
    val down = FloatArray(targets.size) { i -> if (targets[i].growsDown) minOf(need[i], maxOf(0f, ceiling - targets[i].bottom)) else 0f }
    val wantUp = up.copyOf()
    val wantDown = down.copyOf()
    for (a in targets.indices) for (b in targets.indices) {
      val above = targets[a]
      val below = targets[b]
      if (a == b || above.inside == b || below.inside == a) continue
      if (above.left >= below.right || below.left >= above.right) continue
      if (above.bottom > below.top) continue
      val gap = below.top - above.bottom
      if (wantDown[a] + wantUp[b] <= gap) continue
      val half = gap / 2
      down[a] = minOf(down[a], maxOf(half, gap - wantUp[b]))
      up[b] = minOf(up[b], maxOf(half, gap - wantDown[a]))
    }
    return targets.mapIndexed { i, t ->
      // Centred where there's room; where one side is short, the other side takes the rest.
      val upward = minOf(up[i], maxOf(need[i] / 2, need[i] - down[i]))
      val downward = minOf(down[i], need[i] - upward)
      TapArea(t.top - upward, t.bottom + downward, t.left, t.right)
    }
  }

  /**
   * A day's touch areas for its [blocks] and [chips], laid out as the Week grid draws them: [hourHeight] dp to the hour
   * from [firstHour], [hours] tall, [width] wide, a block trimmed by [chipWidth] beside a chip in the slot, and a chip
   * [chipHeight] tall. A chip in its block's bottom strip takes taps across [min] of that strip and below the block; a
   * chip in the slot reaches past the day's right edge, where the next day's own blocks still come first.
   */
  fun day(
    blocks: List<PlacedBlock>,
    chips: List<ChipPlacement>,
    firstHour: Int,
    hours: Int,
    hourHeight: Float,
    width: Float,
    chipWidth: Float,
    chipHeight: Float,
    min: Float = MIN,
  ): DayTaps {
    fun y(minutes: Int) = hourHeight * ((minutes - firstHour * 60) / 60f)
    val blockTargets =
      blocks.map { block ->
        val column = width / block.columns
        val trim = if (chips.any { block in it.trimmed }) chipWidth else 0f
        TapTarget(y(block.from), y(block.to), column * block.column, column * (block.column + 1) - trim)
      }
    val chipTargets =
      chips.map { placement ->
        val below = placement.anchor?.takeIf { placement.below }
        if (below != null) {
          val top = y(below.to) - chipHeight - 1f
          TapTarget(top, top + chipHeight, maxOf(0f, width - min), width, growsUp = false, inside = blocks.indexOf(below).takeIf { it >= 0 })
        } else {
          val top = y(placement.chip.from)
          TapTarget(top, top + chipHeight, width - chipWidth, width - chipWidth + maxOf(chipWidth, min))
        }
      }
    val areas = spans(blockTargets + chipTargets, min, 0f, hourHeight * hours)
    return DayTaps(areas.take(blocks.size), areas.drop(blocks.size))
  }
}
