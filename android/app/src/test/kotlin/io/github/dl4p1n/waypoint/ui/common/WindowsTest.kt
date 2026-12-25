package io.github.dl4p1n.waypoint.ui.common

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dialog or menu opens in a window of its own, which forgets the picked text size unless it's one of Windows.kt's. */
class WindowsTest {
  @Test
  fun every_dialog_and_menu_is_one_that_follows_the_text_size() {
    val plain = Regex("""androidx\.compose\.(ui\.window\.(Dialog|Popup)|material3\.(\w*AlertDialog|\w*DatePickerDialog|TimePickerDialog|DropdownMenu|ExposedDropdownMenu\w*|ModalBottomSheet|TooltipBox))\b""")
    val files = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" && it.name != "Windows.kt" }.toList()
    assertTrue("No screens were found to check", files.size > 50)
    assertEquals(emptyList<String>(), files.flatMap { file -> file.readLines().filter { plain.containsMatchIn(it) }.map { "${file.name}: $it" } })
  }
}
