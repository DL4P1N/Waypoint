package io.github.dl4p1n.waypoint.ui.common

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The look's motion: with the phone's animations off every change lands at once, with them on a change moves for a
 * moment and ends at exactly the layout it would have had, and keyed rows keep who they are as rows come and go.
 */
@RunWith(AndroidJUnit4::class)
class MotionTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  /** Past Appear's first read, so what follows counts as a change. */
  private fun pastTheFirstRead() {
    compose.waitForIdle()
    Thread.sleep(500)
  }

  private fun appearing(reduce: Boolean, shown: () -> Boolean) {
    compose.setContent {
      CompositionLocalProvider(LocalReducedMotion provides reduce) {
        Column {
          Appear(shown()) { Box(Modifier.fillMaxWidth().height(80.dp).testTag("card")) }
        }
      }
    }
  }

  @Test
  fun with_animations_off_a_card_is_there_at_once() {
    var shown by mutableStateOf(false)
    appearing(reduce = true) { shown }
    pastTheFirstRead()
    compose.mainClock.autoAdvance = false
    shown = true
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeByFrame()
    compose.onNodeWithTag("card").assertHeightIsEqualTo(80.dp)
    val bounds = compose.onNodeWithTag("card").getUnclippedBoundsInRoot()
    assertTrue("the card sits at the top, not part way up: ${bounds.top}", bounds.top.value == 0f)
  }

  @Test
  fun with_animations_on_a_card_lifts_in_and_ends_where_it_belongs() {
    var shown by mutableStateOf(false)
    appearing(reduce = false) { shown }
    pastTheFirstRead()
    compose.mainClock.autoAdvance = false
    shown = true
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeBy(48)
    // Part way: still lifting into place.
    val moving = compose.onNodeWithTag("card").getUnclippedBoundsInRoot()
    assertTrue("part way in, the card is still below its place: ${moving.top}", moving.top.value > 0f)
    compose.mainClock.advanceTimeBy(400)
    compose.onNodeWithTag("card").assertHeightIsEqualTo(80.dp)
    assertTrue(compose.onNodeWithTag("card").getUnclippedBoundsInRoot().top.value == 0f)
  }

  @Test
  fun with_animations_off_a_new_view_replaces_the_old_at_once() {
    var week by mutableStateOf(1)
    compose.setContent {
      CompositionLocalProvider(LocalReducedMotion provides true) {
        PageSwap(week, direction = { from, to -> to.compareTo(from) }) { Text("Week $it", Modifier.testTag("week-$it")) }
      }
    }
    compose.mainClock.autoAdvance = false
    week = 2
    repeat(3) { compose.mainClock.advanceTimeByFrame() }
    compose.onNodeWithTag("week-1").assertDoesNotExist()
    compose.onNodeWithTag("week-2").assertExists()
  }

  @Test
  fun keyed_rows_keep_who_they_are_as_rows_come_and_go() {
    val rows = mutableStateListOf("Milk", "Eggs")
    var made = 0
    compose.setContent {
      LazyColumn {
        items(rows, key = { it }) { row ->
          // Made once per row: a row that kept its place in the list keeps this.
          val number = remember { ++made }
          Text("$row $number", Modifier.then(calmItem()).testTag(row))
        }
      }
    }
    compose.onNodeWithTag("Eggs").assertTextEquals("Eggs 2")
    compose.runOnIdle { rows.add(0, "Bread") }
    compose.waitForIdle()
    compose.onNodeWithTag("Eggs").assertTextEquals("Eggs 2")
    compose.onNodeWithTag("Milk").assertTextEquals("Milk 1")
    compose.onNodeWithTag("Bread").assertTextEquals("Bread 3")
    compose.runOnIdle { rows.remove("Milk") }
    compose.waitForIdle()
    compose.onNodeWithTag("Milk").assertDoesNotExist()
    compose.onNodeWithTag("Eggs").assertTextEquals("Eggs 2")
  }

  @Test
  fun rows_in_a_column_fold_away_and_keep_who_they_are() {
    val rows = mutableStateListOf("Mon", "Tue", "Wed")
    var made = 0
    compose.setContent {
      CompositionLocalProvider(LocalReducedMotion provides false) {
        Column {
          CalmRows(rows, key = { it }) { row ->
            val number = remember { ++made }
            Text("$row $number", Modifier.testTag(row))
          }
        }
      }
    }
    pastTheFirstRead()
    compose.mainClock.autoAdvance = false
    compose.runOnIdle { rows.remove("Tue") }
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeBy(32)
    // Folding away where it was, not gone in a flash.
    compose.onNodeWithTag("Tue").assertExists()
    compose.mainClock.advanceTimeBy(400)
    compose.onNodeWithTag("Tue").assertDoesNotExist()
    compose.onNodeWithTag("Wed").assertTextEquals("Wed 3")
    compose.runOnIdle { rows.add(1, "Thu") }
    compose.mainClock.advanceTimeBy(400)
    compose.onNodeWithTag("Mon").assertTextEquals("Mon 1")
    compose.onNodeWithTag("Wed").assertTextEquals("Wed 3")
    compose.onNodeWithText("Thu 4").assertExists()
  }

  @Test
  fun a_row_folding_away_ignores_taps() {
    val rows = mutableStateListOf("Mon", "Tue")
    val tapped = mutableListOf<String>()
    compose.setContent {
      CompositionLocalProvider(LocalReducedMotion provides false) {
        Column {
          CalmRows(rows, key = { it }) { row -> Text(row, Modifier.fillMaxWidth().height(48.dp).clickable { tapped += row }.testTag(row)) }
        }
      }
    }
    pastTheFirstRead()
    compose.mainClock.autoAdvance = false
    compose.runOnIdle { rows.remove("Tue") }
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeBy(32)

    // A second Remove on a row that's on its way out does nothing; the rows staying still answer.
    compose.onNodeWithTag("Tue").performClick()
    compose.onNodeWithTag("Mon").performClick()
    compose.mainClock.advanceTimeBy(400)

    assertEquals(listOf("Mon"), tapped)
  }

  @Test
  fun a_card_going_away_ignores_taps() {
    var shown by mutableStateOf(true)
    var taps = 0
    compose.setContent {
      CompositionLocalProvider(LocalReducedMotion provides false) {
        Column { Appear(shown) { Box(Modifier.fillMaxWidth().height(80.dp).clickable { taps++ }.testTag("card")) } }
      }
    }
    pastTheFirstRead()
    compose.mainClock.autoAdvance = false
    shown = false
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeBy(32)

    compose.onNodeWithTag("card").performClick()
    compose.mainClock.advanceTimeBy(400)

    assertEquals(0, taps)
  }

  @Test
  fun with_animations_off_a_row_taken_away_goes_at_once() {
    val rows = mutableStateListOf("Mon", "Tue")
    compose.setContent {
      CompositionLocalProvider(LocalReducedMotion provides true) {
        Column { CalmRows(rows, key = { it }) { row -> Text(row, Modifier.testTag(row)) } }
      }
    }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    compose.runOnIdle { rows.remove("Tue") }
    repeat(3) { compose.mainClock.advanceTimeByFrame() }
    compose.onNodeWithTag("Tue").assertDoesNotExist()
  }
}
