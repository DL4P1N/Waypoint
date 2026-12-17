package io.github.dl4p1n.waypoint.week

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** Touch areas on the Week grid: 48dp where there's room, never over a neighbour, and no gap between two that meet. */
class WeekTouchTest {
  private val day = LocalDate(2026, 12, 9)

  private fun entry(title: String, from: Int, to: Int) = WeekEntry(day, LocalTime(from / 60, from % 60), LocalTime(to / 60, to % 60), title, WeekBlockKind.Event)

  private fun block(title: String, from: Int, to: Int, column: Int = 0, columns: Int = 1, cluster: Int = 0) = PlacedBlock(entry(title, from, to), from, to, column, columns, cluster)

  @Test
  fun a_short_block_alone_takes_48dp_centred_on_where_it_is_drawn() {
    val (area) = WeekTouch.spans(listOf(TapTarget(100f, 108f, 0f, 52f)))
    assertEquals(TapArea(80f, 128f, 0f, 52f), area)
  }

  @Test
  fun a_tall_block_keeps_its_drawn_height() {
    val (area) = WeekTouch.spans(listOf(TapTarget(100f, 160f, 0f, 52f)))
    assertEquals(TapArea(100f, 160f, 0f, 52f), area)
  }

  @Test
  fun at_the_top_of_the_grid_the_area_reaches_down_instead() {
    val (area) = WeekTouch.spans(listOf(TapTarget(0f, 8f, 0f, 52f)), ceiling = 500f)
    assertEquals(TapArea(0f, 48f, 0f, 52f), area)
  }

  @Test
  fun two_short_blocks_close_together_share_the_gap_at_its_middle() {
    val (first, second) = WeekTouch.spans(listOf(TapTarget(100f, 108f, 0f, 52f), TapTarget(118f, 126f, 0f, 52f)))
    assertEquals(113f, first.bottom)
    assertEquals(113f, second.top)
    // With no room between them, each reaches the other way for the rest.
    assertEquals(65f, first.top)
    assertEquals(161f, second.bottom)
  }

  @Test
  fun next_to_a_tall_block_the_short_one_takes_the_whole_gap() {
    val (tall, short) = WeekTouch.spans(listOf(TapTarget(40f, 100f, 0f, 52f), TapTarget(110f, 118f, 0f, 52f)))
    assertEquals(TapArea(40f, 100f, 0f, 52f), tall)
    assertEquals(100f, short.top)
    assertEquals(48f, short.height)
  }

  @Test
  fun back_to_back_short_blocks_never_reach_over_each_other() {
    val areas = WeekTouch.spans(listOf(TapTarget(100f, 108f, 0f, 52f), TapTarget(108f, 116f, 0f, 52f), TapTarget(116f, 124f, 0f, 52f)))
    for (i in 0 until areas.size - 1) assertTrue(areas[i].bottom <= areas[i + 1].top)
    assertEquals(108f, areas[0].bottom)
    assertEquals(116f, areas[2].top)
    assertEquals(48f, areas[0].height)
    assertEquals(48f, areas[2].height)
  }

  @Test
  fun blocks_side_by_side_grow_on_their_own() {
    val (left, right) = WeekTouch.spans(listOf(TapTarget(100f, 108f, 0f, 60f), TapTarget(104f, 112f, 60f, 120f)))
    assertEquals(48f, left.height)
    assertEquals(48f, right.height)
  }

  @Test
  fun a_chip_in_its_blocks_strip_reaches_down_out_of_the_block_and_across_48dp() {
    val anchor = block("Lab", 14 * 60, 15 * 60, cluster = 0)
    val chip = MoreChip(day, 14 * 60 + 15, listOf(entry("Study group", 14 * 60 + 15, 15 * 60)), 0)
    val taps = WeekTouch.day(listOf(anchor), listOf(ChipPlacement(chip, anchor, true, emptyList())), 8, 14, 48f, 52f, 22f, 18f)
    val area = taps.chips.single()
    val anchorBottom = 48f * 7
    assertEquals(anchorBottom - 18f - 1f, area.top)
    assertEquals(48f, area.height)
    assertEquals(4f, area.left)
    assertEquals(48f, area.width)
    assertEquals(TapArea(48f * 6, anchorBottom, 0f, 52f), taps.blocks.single())
  }

  @Test
  fun a_chip_in_the_slot_reaches_past_the_day_and_stops_short_of_the_block_below() {
    val short = block("Quiz", 14 * 60, 14 * 60 + 20, cluster = 0)
    val next = block("Seminar", 14 * 60 + 40, 16 * 60, cluster = 1)
    val chip = MoreChip(day, 14 * 60, listOf(entry("Office hours", 14 * 60, 14 * 60 + 20)), 0)
    val taps = WeekTouch.day(listOf(short, next), listOf(ChipPlacement(chip, short, false, listOf(short))), 8, 14, 48f, 52f, 22f, 18f)
    val area = taps.chips.single()
    assertEquals(30f, area.left)
    assertEquals(78f, area.right)
    // The Seminar is drawn from 14:40; the chip never reaches over it.
    assertTrue(area.bottom <= 48f * 6 + 32f)
    assertTrue(taps.blocks[1].top >= area.bottom)
    // The trimmed Quiz still takes 48dp of height beside the chip.
    assertEquals(30f, taps.blocks[0].width)
    assertEquals(48f, taps.blocks[0].height)
  }
}
