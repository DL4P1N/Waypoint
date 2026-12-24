package io.github.dl4p1n.waypoint

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A screen does what it was opened for once, not again when it comes back. */
class FreshStartTest {
  @Test
  fun only_a_first_opening_acts_on_its_intent() {
    assertTrue(freshStart(restored = false, Intent.FLAG_ACTIVITY_NEW_TASK))
    assertFalse(freshStart(restored = true, Intent.FLAG_ACTIVITY_NEW_TASK))
    assertFalse(freshStart(restored = false, Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
  }

  @Test
  fun the_session_card_asks_before_starting() {
    // The rule only helps where it's used; a device is needed to see Recents itself.
    val source = java.io.File("src/main/kotlin/io/github/dl4p1n/waypoint/ui/session/SessionActivity.kt").readText()
    assertTrue("if (freshStart(savedInstanceState != null, intent.flags)) model.handle(intent)" in source)
  }

  @Test
  fun back_opens_the_app_only_when_nothing_of_waypoints_is_under_the_screen() {
    // A notification opened it with the app closed: Back shows the app's first page, not the launcher.
    assertTrue(backOpensApp(taskRoot = true))
    // Opened from To do: Back is that page again.
    assertFalse(backOpensApp(taskRoot = false))
  }

  @Test
  fun the_session_card_goes_back_by_that_rule_from_its_arrow_and_the_phones_back() {
    val source = java.io.File("src/main/kotlin/io/github/dl4p1n/waypoint/ui/session/SessionActivity.kt").readText()
    assertTrue("if (backOpensApp(isTaskRoot)) startActivity(Intent(this, MainActivity::class.java))" in source)
    assertTrue("BackHandler { leave() }" in source)
    assertTrue("onBack = ::leave" in source)
    assertFalse("onBack = ::finish" in source)
  }
}
