package io.github.dl4p1n.waypoint.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraRefusalTest {
  @Test
  fun a_dismissed_prompt_is_asked_again_and_only_a_second_one_is_blocked() {
    // Android 11 and later report a prompt dismissed by a tap outside it as one that can't be asked again.
    assertEquals(CameraRefusal.AskAgain, cameraRefusal(mayAskAgain = false, refusedBefore = false))
    assertEquals(CameraRefusal.Blocked, cameraRefusal(mayAskAgain = false, refusedBefore = true))
    assertEquals(CameraRefusal.AskAgain, cameraRefusal(mayAskAgain = true, refusedBefore = false))
    assertEquals(CameraRefusal.AskAgain, cameraRefusal(mayAskAgain = true, refusedBefore = true))
  }
}
