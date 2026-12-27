package io.github.dl4p1n.waypoint.ui.todo

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app's messages reach one page's bar, never two: To do and Week both stay alive in the pager, and only the page
 * showing takes a message.
 */
class MessageBusTest {
  @Test
  fun a_message_waits_until_a_page_takes_it() = runBlocking {
    val bus = MessageBus()
    val saved = UiMessage("Saved Made up errand")
    bus.say(saved)

    assertSame(saved, withTimeout(1_000) { bus.messages.first() })
  }

  @Test
  fun only_one_page_takes_a_message() {
    val bus = MessageBus()
    val saved = UiMessage("Saved Made up errand")
    bus.say(saved)

    assertTrue(bus.take(saved))
    assertFalse("a second page doesn't show it too", bus.take(saved))
  }

  @Test
  fun a_newer_message_takes_the_place_of_one_not_shown_yet() = runBlocking {
    val bus = MessageBus()
    val older = UiMessage("Saved Made up errand")
    val newer = UiMessage("Deleted Made up errand")
    bus.say(older)
    bus.say(newer)

    assertFalse(bus.take(older))
    assertEquals(newer.text, withTimeout(1_000) { bus.messages.first() }.text)
    assertTrue(bus.take(newer))
  }

  @Test
  fun a_message_hears_when_a_page_has_taken_it_and_not_when_it_was_never_shown() {
    val bus = MessageBus()
    var shown = 0
    val lost = UiMessage("Waypoint's data on this phone was damaged").whenTaken { shown++ }
    bus.say(lost)
    bus.say(UiMessage("Saved Made up errand"))
    assertFalse(bus.take(lost))
    assertEquals("Replaced before any page showed it, so it's still to be said", 0, shown)

    val seen = UiMessage("Waypoint's data on this phone was damaged").whenTaken { shown++ }
    bus.say(seen)
    assertTrue(bus.take(seen))
    assertFalse(bus.take(seen))
    assertEquals(1, shown)
  }
}
