package io.github.dl4p1n.waypoint.backup

import io.github.dl4p1n.waypoint.data.Sync
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime

/** The copies' names and rules, as Android's BackupFilesTest has them, on the iPhone's kotlinx-datetime. */
class BackupNamesTest {
  private val at = LocalDateTime(2026, 12, 8, 14, 5, 9)

  @Test
  fun names_read_as_the_time_they_were_made() {
    assertEquals("waypoint-2026-12-08-140509.db", BackupNames.name(at))
    assertEquals("waypoint-2026-12-08-140509-before-restore.db", BackupNames.name(at, beforeRestore = true))
    assertEquals(SavedCopy("waypoint-2026-12-08-140509.db", at, false), BackupNames.parse("waypoint-2026-12-08-140509.db"))
    assertEquals(SavedCopy("waypoint-2026-12-08-140509-before-restore.db", at, true), BackupNames.parse("waypoint-2026-12-08-140509-before-restore.db"))
  }

  @Test
  fun other_files_are_not_copies() {
    assertNull(BackupNames.parse("waypoint-2026-12-08-140509.db.partial"))
    assertNull(BackupNames.parse("waypoint-2026-13-08-140509.db"))
    assertNull(BackupNames.parse("notes.db"))
  }

  @Test
  fun a_damaged_database_kept_before_a_restore_is_never_a_copy_and_goes_after_two_weeks() {
    val name = BackupNames.damagedName(at, emptySet())
    assertEquals("waypoint-2026-12-08-140509-damaged.db", name)
    assertEquals("waypoint-2026-12-08-140510-damaged.db", BackupNames.damagedName(at, setOf(name)))
    // It can't be restored, so it's never listed with the copies.
    assertNull(BackupNames.parse(name))
    assertEquals(emptyList(), BackupNames.copies(listOf(name, "$name-wal")))

    val files = listOf(name, "$name-wal", "$name.partial", "waypoint-2026-12-08-140509.db", "waypoint-2026-12-08-140509-before-restore.db", "waypoint-2026-12-09-080000-damaged.db", "notes-damaged.db")
    assertEquals(emptyList(), BackupNames.damagedToRemove(files, LocalDateTime(2026, 12, 21, 23, 0, 0)), "Kept for ${BackupFormat.KEPT} days")
    // Then it goes, with the log kept beside it and anything left half written. A real copy is never among them.
    assertEquals(listOf(name, "$name-wal", "$name.partial"), BackupNames.damagedToRemove(files, LocalDateTime(2026, 12, 22, 0, 0, 0)))
  }

  @Test
  fun two_copies_in_one_second_get_the_next_free_second() {
    assertEquals("waypoint-2026-12-08-140510.db", BackupNames.freeName(at, false, setOf("waypoint-2026-12-08-140509.db")))
    assertEquals("waypoint-2026-12-08-235959.db", BackupNames.freeName(LocalDateTime(2026, 12, 8, 23, 59, 59), false, emptySet()))
    assertEquals("waypoint-2026-12-09-000000.db", BackupNames.freeName(LocalDateTime(2026, 12, 8, 23, 59, 59), false, setOf("waypoint-2026-12-08-235959.db")))
  }

  @Test
  fun a_daily_copy_is_due_once_a_day_and_a_before_restore_copy_does_not_count() {
    assertTrue(BackupNames.isDue(listOf(SavedCopy("x", at, beforeRestore = true)), at))
    assertTrue(!BackupNames.isDue(listOf(SavedCopy("x", LocalDateTime(2026, 12, 8, 1, 0, 0), false)), at))
  }

  @Test
  fun old_copies_go_by_the_pcs_rules() {
    val daily = (0 until 20).map { day -> LocalDateTime(2026, 11, 10 + day, 9, 0, 0).let { SavedCopy(BackupNames.name(it), it, false) } }
    val before = (0 until 5).map { day -> LocalDateTime(2026, 11, 1 + day, 9, 0, 0).let { SavedCopy(BackupNames.name(it, true), it, true) } }
    val now = LocalDateTime(2026, 11, 29, 12, 0, 0)
    val gone = BackupNames.toRemove(daily + before, now, keep = daily[0].name)
    // The newest 14 daily ones stay; of the 6 older, all are 14 days old or more but the kept one stays.
    assertEquals(daily.take(6).drop(1).map { it.name }.toSet() + before.take(2).map { it.name }, gone.map { it.name }.toSet())
  }

  @Test
  fun looking_through_several_backups_keeps_the_copy_from_before_the_first_restore() {
    // Six restores a minute apart: the first copy is the only one holding how things really were.
    val before = (0 until 6).map { minute -> LocalDateTime(2026, 12, 8, 14, minute, 0).let { SavedCopy(BackupNames.name(it, true), it, true) } }
    assertEquals(emptyList(), BackupNames.toRemove(before, at))
    // They all stay for the PC's 14 days, and only the newest 3 after that.
    assertEquals(emptyList(), BackupNames.toRemove(before, LocalDateTime(2026, 12, 21, 23, 0, 0)))
    assertEquals(before.take(3).map { it.name }.toSet(), BackupNames.toRemove(before, LocalDateTime(2026, 12, 22, 0, 0, 0)).map { it.name }.toSet())
  }

  @Test
  fun labels_say_the_day_and_time() {
    assertEquals("Tuesday, Dec 8 at 2:05 PM", BackupNames.label(at))
    assertEquals("Wednesday, Dec 9 at 12:00 AM (before a restore)", BackupNames.label(SavedCopy("x", LocalDateTime(2026, 12, 9, 0, 0, 0), true)))
  }

  @Test
  fun a_restore_replaces_bookkeeping_and_tombstones_first_then_synced_tables_then_the_phone_only_ones() {
    val tables = Sync.TABLES + Sync.BOOKKEEPING + listOf("zeta_cards", "tombstones", "alpha_cards", "room_master_table")
    assertEquals(Sync.BOOKKEEPING + "tombstones" + Sync.TABLES + listOf("alpha_cards", "zeta_cards"), BackupFormat.restoredTables(tables))
  }
}
