package io.github.dl4p1n.waypoint.core

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text shared to Waypoint goes in To do's capture box, and the box reads it as it reads typing. */
class CaptureDraftTest {
  @Test
  fun shared_text_comes_in_with_its_subject_when_that_adds_something() {
    assertEquals("Call the made-up dentist tomorrow", CaptureDraft.fromShare("  Call the made-up dentist tomorrow ", null))
    assertEquals("Made-up article https://example.invalid/a", CaptureDraft.fromShare("https://example.invalid/a", "Made-up article"))
    assertEquals("Made-up article https://example.invalid/a", CaptureDraft.fromShare("Made-up article https://example.invalid/a", "made-up article"))
    assertEquals("Only a subject", CaptureDraft.fromShare("", "Only a subject"))
    assertNull(CaptureDraft.fromShare("  ", null))
    assertEquals(CaptureDraft.MAX_LENGTH, CaptureDraft.fromShare("x".repeat(5_000), null)!!.length)
  }

  @Test
  fun a_draft_goes_after_anything_already_typed() {
    assertEquals("Buy stamps", CaptureDraft.merged("", "Buy stamps"))
    assertEquals("Remember Buy stamps", CaptureDraft.merged("Remember ", "Buy stamps"))
    assertEquals("Half typed", CaptureDraft.merged("Half typed", ""))
  }

  @Test
  fun a_shared_line_is_read_by_the_same_quick_capture_as_typing() {
    val now = LocalDateTime.of(2026, 12, 9, 10, 0)
    val result = QuickCapture.parse(CaptureDraft.fromShare("Return the made-up library book tomorrow", null)!!, now)
    assertTrue(result is CaptureResult.Added)
    assertEquals(now.toLocalDate().plusDays(1), (result as CaptureResult.Added).capture.toItem().dueDate)
  }
}
