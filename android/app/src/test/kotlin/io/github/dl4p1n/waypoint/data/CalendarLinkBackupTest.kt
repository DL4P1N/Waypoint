package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.data.calendar.CalendarLinkStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Calendar links are secrets: Android's backups and device transfers leave their file out (plan 2.8). */
class CalendarLinkBackupTest {
  private fun rules(name: String) = File("src/main/res/xml/$name").readText()

  private val exclude = "<exclude domain=\"sharedpref\" path=\"${CalendarLinkStore.FILE}.xml\" />"

  @Test
  fun backups_leave_the_links_out() {
    assertEquals(1, Regex(Regex.escape(exclude)).findAll(rules("backup_rules.xml")).count())
    // Cloud backup and device transfer, on Android 12 and up.
    assertEquals(2, Regex(Regex.escape(exclude)).findAll(rules("data_extraction_rules.xml")).count())
  }
}
