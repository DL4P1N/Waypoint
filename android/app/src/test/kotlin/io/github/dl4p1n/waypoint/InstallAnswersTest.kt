package io.github.dl4p1n.waypoint

import io.github.dl4p1n.waypoint.data.evening.EveningPrefsTest.MapPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Android allows is asked again after a reinstall or on a new phone, whatever its backup brought back. */
class InstallAnswersTest {
  private fun rules(name: String, folder: String = "xml") = File("src/main/res/$folder/$name").readText()

  @Test
  fun a_restored_backup_does_not_bring_back_the_answers_about_permissions() {
    val backedUp = MapPreferences()
    val before = Settings(backedUp, install = MapPreferences())
    before.hideDone = true
    before.notificationsAnswered = true
    before.exactAlarmsAnswered = true
    before.inexactNoted = true
    before.nearbyDenied = true
    assertTrue(before.notificationsAnswered && before.exactAlarmsAnswered && before.inexactNoted && before.nearbyDenied)

    // The new install: the backed up file came back, and the install's own starts empty.
    val after = Settings(backedUp, install = MapPreferences())
    assertTrue(after.hideDone)
    assertFalse(after.notificationsAnswered)
    assertFalse(after.exactAlarmsAnswered)
    assertFalse(after.inexactNoted)
    assertFalse(after.nearbyDenied)
  }

  @Test
  fun the_answers_stay_out_of_backups_and_transfers() {
    val exclude = Regex(Regex.escape("<exclude domain=\"sharedpref\" path=\"${Settings.THIS_INSTALL}.xml\" />"))
    assertEquals(1, exclude.findAll(rules("backup_rules.xml", "xml-v28")).count())
    assertEquals(2, exclude.findAll(rules("data_extraction_rules.xml")).count())
  }
}
