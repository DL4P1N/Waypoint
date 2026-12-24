package io.github.dl4p1n.waypoint

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Turning the phone, or its dark theme or text size changing, never starts a screen again with its forms empty. */
class ActivityRestartTest {
  @Test
  fun every_screen_redraws_for_these_changes_instead_of_starting_again() {
    val manifest = File("src/main/AndroidManifest.xml").readText()
    val screens = Regex("<activity\\s[^>]*>").findAll(manifest).map { it.value }.filter { "NoDisplay" !in it }.toList()
    assertEquals(4, screens.size)
    val wanted = setOf("orientation", "screenSize", "smallestScreenSize", "screenLayout", "uiMode", "fontScale", "density", "keyboard", "keyboardHidden", "navigation")
    screens.forEach { screen ->
      val handled = Regex("android:configChanges=\"([^\"]*)\"").find(screen)?.groupValues?.get(1).orEmpty().split('|').toSet()
      assertEquals(screen, emptySet<String>(), wanted - handled)
    }
  }
}
