package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.data.calendar.CalendarLinkStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calendar links are secrets: Android's backups and device transfers leave their file out (plan 2.8). */
class CalendarLinkBackupTest {
  private fun rules(name: String, folder: String = "xml") = File("src/main/res/$folder/$name").readText()

  private val exclude = "<exclude domain=\"sharedpref\" path=\"${CalendarLinkStore.FILE}.xml\" />"

  @Test
  fun backups_leave_the_links_out() {
    assertEquals(1, Regex(Regex.escape(exclude)).findAll(rules("backup_rules.xml", "xml-v28")).count())
    // Cloud backup and device transfer, on Android 12 and up.
    assertEquals(2, Regex(Regex.escape(exclude)).findAll(rules("data_extraction_rules.xml")).count())
  }

  @Test
  fun the_daily_copies_stay_out_of_googles_backup_so_the_lists_fit_in_its_25_mb() {
    val copies = Regex("<exclude domain=\"file\" path=\"backups/?\" />")
    val rules = rules("data_extraction_rules.xml")
    assertEquals(1, copies.findAll(rules.substringAfter("<cloud-backup").substringBefore("</cloud-backup>")).count())
    // A cable has no such limit, so they still go straight to a new phone.
    assertEquals(0, copies.findAll(rules.substringAfter("<device-transfer>")).count())
    // Android 9 to 11 can't tell the two apart when leaving something out.
    assertEquals(1, copies.findAll(rules("backup_rules.xml", "xml-v28")).count())
  }

  @Test
  fun a_cloud_backup_is_made_only_when_the_screen_lock_encrypts_it() {
    // Android 12 and up.
    assertTrue("<cloud-backup disableIfNoEncryptionCapabilities=\"true\">" in rules("data_extraction_rules.xml"))

    // Android 9 to 11: every include asks for that, or for a transfer straight to the new phone.
    val includes = Regex("<include [^>]*>").findAll(rules("backup_rules.xml", "xml-v28")).map { it.value }.toList()
    assertTrue(includes.isNotEmpty())
    assertTrue(includes.all { "requireFlags=\"clientSideEncryption\"" in it || "requireFlags=\"deviceToDeviceTransfer\"" in it })

    // Android 8 can't ask for it, so nothing the app keeps is named.
    assertEquals(
      listOf("<include domain=\"file\" path=\"nothing-is-backed-up-on-android-8\" />"),
      Regex("<include [^>]*>").findAll(rules("backup_rules.xml")).map { it.value }.toList(),
    )
  }
}
