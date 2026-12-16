package io.github.dl4p1n.waypoint.ui.theme

import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.look.Backgrounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StartingWindowTest {
  @Test
  fun blackKeepsTheDefaultTheme() {
    assertEquals(R.style.Theme_Waypoint, StartingWindow.styleFor("black"))
    assertEquals(R.style.Theme_Waypoint, StartingWindow.styleFor("nonsense"))
  }

  @Test
  fun everyOtherBackgroundHasItsOwnTheme() {
    val styles = Backgrounds.all.filter { it.name != "black" }.map { StartingWindow.styleFor(it.name) }
    assertEquals(4, styles.toSet().size)
    styles.forEach { assertNotEquals(R.style.Theme_Waypoint, it) }
  }
}
