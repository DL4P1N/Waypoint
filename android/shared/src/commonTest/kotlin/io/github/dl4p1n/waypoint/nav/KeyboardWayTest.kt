package io.github.dl4p1n.waypoint.nav

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyboardWayTest {
  @Test
  fun done_search_and_go_put_the_keyboard_away() {
    assertTrue(KeyboardWay.closesAfter(ActionKey.Done, typed = "1:00 AM"))
    assertTrue(KeyboardWay.closesAfter(ActionKey.Search, typed = "book"))
    assertTrue(KeyboardWay.closesAfter(ActionKey.Go, typed = "example.com"))
    assertTrue(KeyboardWay.closesAfter(ActionKey.Send, typed = "Call the made-up bank"))
  }

  @Test
  fun a_key_that_found_or_saved_nothing_still_puts_the_keyboard_away() {
    assertTrue(KeyboardWay.closesAfter(ActionKey.Search, typed = "nothing has this"))
    assertTrue(KeyboardWay.closesAfter(ActionKey.Search, typed = ""))
    assertTrue(KeyboardWay.closesAfter(ActionKey.Done, typed = ""))
  }

  @Test
  fun a_box_that_takes_several_lines_keeps_the_keyboard_while_lines_are_added() {
    assertFalse(KeyboardWay.closesAfter(ActionKey.Send, several = true, typed = "Buy stamps"))
    assertFalse(KeyboardWay.closesAfter(ActionKey.Done, several = true, typed = "Oat milk"))
    assertFalse(KeyboardWay.closesAfter(ActionKey.Done, several = true, typed = "  Phone charger "))
  }

  @Test
  fun the_key_pressed_on_an_empty_box_for_several_lines_puts_the_keyboard_away() {
    assertTrue(KeyboardWay.closesAfter(ActionKey.Send, several = true, typed = ""))
    assertTrue(KeyboardWay.closesAfter(ActionKey.Done, several = true, typed = "   "))
  }

  @Test
  fun next_and_a_new_line_never_put_the_keyboard_away() {
    assertFalse(KeyboardWay.closesAfter(ActionKey.Next, typed = "Prof. Quill"))
    assertFalse(KeyboardWay.closesAfter(ActionKey.Next, typed = ""))
    assertFalse(KeyboardWay.closesAfter(ActionKey.NewLine, typed = "First line"))
    assertFalse(KeyboardWay.closesAfter(ActionKey.NewLine, several = true, typed = ""))
  }

  @Test
  fun the_done_strip_shows_whenever_the_keyboard_is_up() {
    // A number pad has no key of its own, and nothing tells the pads apart, so the strip is there for every keyboard.
    assertTrue(KeyboardWay.stripShown(keyboardUp = true))
    assertFalse(KeyboardWay.stripShown(keyboardUp = false))
  }

  @Test
  fun save_puts_the_keyboard_away_and_a_button_that_adds_line_after_line_leaves_it() {
    assertTrue(KeyboardWay.closesOnButton())
    assertFalse(KeyboardWay.closesOnButton(several = true))
  }

  @Test
  fun every_save_on_bedtime_and_in_settings_puts_the_keyboard_away() {
    // The rule only helps where it's used. These are the pages with boxes and a Save beside them.
    val pages = "android/composeApp/src/commonMain/kotlin/io/github/dl4p1n/waypoint/composeapp"
    val keeps = Regex("""Button\(\s*"(Save|Add shift|Day off)",\s*(?:onClick = )?(\w+)""")
    val found = ArrayList<String>()
    for (file in listOf("bedtime/BedtimeScreen.kt", "settings/WorkSection.kt", "settings/LeaveSection.kt")) {
      for (button in keeps.findAll(RepoFiles.text("$pages/$file"))) {
        found += "$file ${button.groupValues[1]}"
        assertEquals("savingClick", button.groupValues[2], "$file: ${button.groupValues[1]} leaves the keyboard up")
      }
    }
    assertEquals(
      listOf("bedtime/BedtimeScreen.kt Save", "settings/WorkSection.kt Save", "settings/WorkSection.kt Add shift", "settings/WorkSection.kt Day off", "settings/WorkSection.kt Save", "settings/LeaveSection.kt Save"),
      found,
    )
  }
}
