package io.github.dl4p1n.waypoint.backup

import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import java.time.Instant
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The copies kept on the phone follow the PC's rules: its names, one a day, 14 kept, and those from before a restore for 14 days and the newest 3 after. */
class BackupFilesTest {
  private val now = LocalDateTime.of(2026, 12, 8, 14, 5, 9)

  @Test
  fun names_read_as_the_time_they_were_made() {
    assertEquals("waypoint-2026-12-08-140509.db", BackupFiles.name(now))
    assertEquals("waypoint-2026-12-08-140509-before-restore.db", BackupFiles.name(now, beforeRestore = true))
    assertEquals(BackupCopy("waypoint-2026-12-08-140509.db", now, false), BackupFiles.parse("waypoint-2026-12-08-140509.db"))
    assertEquals(true, BackupFiles.parse("waypoint-2026-12-08-140509-before-restore.db")?.beforeRestore)
  }

  @Test
  fun other_files_are_not_copies() {
    assertNull(BackupFiles.parse("waypoint-2026-12-08-140509.db.partial"))
    assertNull(BackupFiles.parse("waypoint.db"))
    assertNull(BackupFiles.parse("waypoint-yesterday.db"))
    assertNull(BackupFiles.parse("notes.txt"))
  }

  @Test
  fun two_copies_in_one_second_get_the_next_free_second() {
    val taken = setOf(BackupFiles.name(now), BackupFiles.name(now.plusSeconds(1)))
    assertEquals("waypoint-2026-12-08-140511.db", BackupFiles.freeName(now, false, taken))
    assertEquals(BackupFiles.name(now, true), BackupFiles.freeName(now, true, taken))
  }

  @Test
  fun copies_are_listed_newest_first() {
    val names = listOf(BackupFiles.name(now.minusDays(2)), "junk.db", BackupFiles.name(now), BackupFiles.name(now.minusDays(1), true))
    assertEquals(listOf(now, now.minusDays(1), now.minusDays(2)), BackupFiles.copies(names).map { it.at })
  }

  @Test
  fun a_daily_copy_is_due_once_a_day_and_a_before_restore_copy_does_not_count() {
    assertTrue(BackupFiles.isDue(emptyList(), now))
    assertFalse(BackupFiles.isDue(BackupFiles.copies(listOf(BackupFiles.name(now.withHour(1)))), now))
    assertTrue(BackupFiles.isDue(BackupFiles.copies(listOf(BackupFiles.name(now.minusDays(1)))), now))
    assertTrue(BackupFiles.isDue(BackupFiles.copies(listOf(BackupFiles.name(now.withHour(1), true))), now))
  }

  @Test
  fun the_newest_14_daily_copies_always_stay() {
    // One a week for 20 weeks: all old, but the newest 14 stay.
    val copies = BackupFiles.copies((0L until 20L).map { BackupFiles.name(now.minusWeeks(it)) })
    val removed = BackupFiles.toRemove(copies, now)
    assertEquals((14L until 20L).map { now.minusWeeks(it) }, removed.map { it.at })
  }

  @Test
  fun daily_copies_go_only_once_they_are_14_days_old() {
    // Three a day for 7 days: 21 copies, more than 14, but none old enough to go.
    val copies = BackupFiles.copies((0L until 21L).map { BackupFiles.name(now.minusHours(it * 8)) })
    assertEquals(emptyList<BackupCopy>(), BackupFiles.toRemove(copies, now))
  }

  @Test
  fun only_the_newest_3_old_before_restore_copies_stay_and_they_never_push_out_a_daily_one() {
    val before = (0L until 5L).map { BackupFiles.name(now.minusDays(20 + it), beforeRestore = true) }
    val daily = (0L until 14L).map { BackupFiles.name(now.minusDays(30 + it)) }
    val removed = BackupFiles.toRemove(BackupFiles.copies(before + daily), now)
    assertEquals(listOf(now.minusDays(23), now.minusDays(24)), removed.map { it.at })
    assertTrue(removed.all { it.beforeRestore })
  }

  @Test
  fun looking_through_several_backups_keeps_the_copy_from_before_the_first_restore() {
    // Six restores a minute apart, as when looking through backups: the first copy is the only one of how things were.
    val before = (0L until 6L).map { BackupFiles.name(now.minusMinutes(it), beforeRestore = true) }
    assertEquals(emptyList<BackupCopy>(), BackupFiles.toRemove(BackupFiles.copies(before), now))
    // It stays for the PC's 14 days, and goes after them.
    assertEquals(emptyList<BackupCopy>(), BackupFiles.toRemove(BackupFiles.copies(before), now.plusDays(13)))
    assertEquals(listOf(now.minusMinutes(3), now.minusMinutes(4), now.minusMinutes(5)), BackupFiles.toRemove(BackupFiles.copies(before), now.plusDays(14)).map { it.at })
  }

  @Test
  fun the_copy_being_restored_is_kept() {
    val before = (0L until 4L).map { BackupFiles.name(now.minusDays(20 + it), beforeRestore = true) }
    assertEquals(listOf(now.minusDays(23)), BackupFiles.toRemove(BackupFiles.copies(before), now).map { it.at })
    assertEquals(emptyList<BackupCopy>(), BackupFiles.toRemove(BackupFiles.copies(before), now, keep = before.last()))
  }

  @Test
  fun labels_say_the_day_and_time() {
    assertEquals("Tuesday, Dec 8 at 2:05 PM", BackupFiles.label(BackupCopy("x", now, false)))
    assertEquals("Tuesday, Dec 8 at 2:05 PM (before a restore)", BackupFiles.label(BackupCopy("x", now, true)))
  }

  @Test
  fun the_restore_question_names_the_backup() {
    assertEquals(
      "Replace everything in Waypoint with the backup from Tuesday, Dec 8 at 2:05 PM?",
      BackupWords.replaceEverything("Tuesday, Dec 8 at 2:05 PM"),
    )
    assertEquals("Replace everything in Waypoint with that backup?", BackupWords.replaceEverything(null))
  }

  @Test
  fun a_paired_phone_and_the_pc_say_the_same_about_the_other_devices() {
    assertEquals(
      "Changes made since the backup are undone on your other devices too. Anything added since then comes back from them at the next sync.",
      BackupWords.OTHER_DEVICES,
    )
    // The PC asks its own question, in its own code.
    val pc = java.io.File("../../src/Waypoint.Core/Background/ExclusiveRestore.cs").readText()
    assertTrue("public const string OtherDevices = \"${BackupWords.OTHER_DEVICES}\";" in pc)
    // Both phones show it only while paired.
    val android = java.io.File("src/main/kotlin/io/github/dl4p1n/waypoint/ui/settings/BackupSection.kt").readText()
    assertTrue("otherDevices = backups.paired," in android)
    val iphone = java.io.File("../composeApp/src/commonMain/kotlin/io/github/dl4p1n/waypoint/composeapp/settings/BackupSection.kt").readText()
    assertTrue("if (state.paired) Words(BackupWords.OTHER_DEVICES" in iphone)
  }

  @Test
  fun a_file_that_couldnt_be_copied_in_is_never_called_not_a_backup() {
    for (said in listOf(BackupWords.NO_ROOM, BackupWords.CANT_COPY)) {
      assertTrue(said, "isn't a Waypoint backup" !in said && said.contains("nothing was changed"))
    }
    assertTrue(BackupWords.NO_ROOM.contains("too full"))
  }

  @Test
  fun a_damaged_database_kept_before_a_restore_is_not_a_copy() {
    assertEquals(null, BackupFiles.parse("waypoint-2026-12-08-140509-damaged.db"))
    assertEquals(emptyList<BackupCopy>(), BackupFiles.copies(listOf("waypoint-2026-12-08-140509-damaged.db", "waypoint-2026-12-08-140509-damaged.db-wal")))
  }

  @Test
  fun a_file_is_checked_before_anything_changes() {
    val ours = setOf("items", "item_history", "reminders", "tombstones", "room_master_table")
    val info = mapOf("format" to "waypoint-backup", "format_version" to "1", "made_at" to "2026-12-08T14:05:09Z")
    assertEquals(BackupCheck.Ok(WaypointDatabase.VERSION, Instant.parse("2026-12-08T14:05:09Z")), DatabaseCopy.checkTables(ours + "backup_info", info, WaypointDatabase.VERSION))
    // A plain copy of the app's own database, without backup_info, still restores.
    assertEquals(BackupCheck.Ok(1, null), DatabaseCopy.checkTables(ours, emptyMap(), 1))
    assertEquals(BackupCheck.Problem(BackupWords.NEWER), DatabaseCopy.checkTables(ours, info, WaypointDatabase.VERSION + 1))
    assertEquals(BackupCheck.Problem(BackupWords.NEWER), DatabaseCopy.checkTables(ours, info + ("format_version" to "2"), WaypointDatabase.VERSION))
    assertEquals(BackupCheck.Problem(BackupWords.FROM_THE_PC), DatabaseCopy.checkTables(setOf("captures", "items", "item_history"), emptyMap(), 40))
    assertEquals(BackupCheck.Problem(BackupWords.NOT_A_BACKUP), DatabaseCopy.checkTables(setOf("contacts"), emptyMap(), 3))
    assertEquals(BackupCheck.Problem(BackupWords.NOT_A_BACKUP), DatabaseCopy.checkTables(setOf("items", "item_history"), emptyMap(), 2))
  }

  @Test
  fun table_names_are_read_from_their_create_lines() {
    assertEquals("items", DatabaseCopy.tableName("CREATE TABLE IF NOT EXISTS `items` (`id` INTEGER)"))
    assertEquals("room_master_table", DatabaseCopy.tableName("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"))
    assertEquals("item_history", DatabaseCopy.tableName("CREATE TABLE \"item_history\"(x)"))
  }

  @Test
  fun a_restore_replaces_tombstones_first_then_synced_tables_then_the_phone_only_ones() {
    val tables = setOf("room_master_table", "zeta_cards", "tombstones", "alpha_cards") + Sync.TABLES
    assertEquals(listOf("tombstones") + Sync.TABLES + listOf("alpha_cards", "zeta_cards"), DatabaseCopy.restoredTables(tables))
  }
}
