package io.github.dl4p1n.waypoint.backup

import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.datetime.toKotlinLocalDateTime
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A damaged database is kept before Android deletes it, and the app remembers it began again empty (DamagedData).
 * The files are made-up bytes: that Android's SQLite reports the damage and what the app's database then does is
 * DamagedDataOnDeviceTest's, on a phone.
 */
class DamagedDataTest {
  private val home: File = Files.createTempDirectory("waypoint-damaged-test").toFile()
  private val live = File(home, "databases/waypoint.db")
  private val folder = File(home, "files/backups")
  private val place = File(home, "no_backup")
  private val now: LocalDateTime = LocalDateTime.of(2026, 12, 8, 14, 5, 9)
  private val damaged = "the damaged data".toByteArray()

  init {
    live.parentFile!!.mkdirs()
    place.mkdirs()
    live.writeBytes(damaged)
    File(live.path + "-wal").writeText("its newest changes")
  }

  @After
  fun cleanUp() {
    home.deleteRecursively()
  }

  private fun kept() = folder.list().orEmpty().sorted()

  @Test
  fun the_damaged_file_is_kept_with_its_log_and_is_never_one_of_the_copies() {
    assertTrue(DamagedData.keepOnce(folder, live, now))

    assertEquals(listOf("waypoint-2026-12-08-140509-damaged.db", "waypoint-2026-12-08-140509-damaged.db-wal"), kept())
    assertArrayEquals(damaged, File(folder, kept()[0]).readBytes())
    assertEquals("its newest changes", File(folder, kept()[1]).readText())
    assertEquals(emptyList<BackupCopy>(), BackupFiles.copies(kept()))
    assertArrayEquals("Keeping it changes nothing in the file itself", damaged, live.readBytes())
    // It goes by the same rule as one a restore kept.
    assertEquals(emptyList<String>(), BackupNames.damagedToRemove(kept(), now.plusDays(13).toKotlinLocalDateTime()))
    assertEquals(kept(), BackupNames.damagedToRemove(kept(), now.plusDays(14).toKotlinLocalDateTime()).sorted())
  }

  @Test
  fun the_same_damage_reported_again_and_from_many_threads_makes_one_copy() {
    val start = CountDownLatch(1)
    val said = AtomicInteger()
    val threads = (1..8).map { n -> thread { start.await(); if (DamagedData.keepOnce(folder, live, now.plusSeconds(n.toLong()))) said.incrementAndGet() } }
    start.countDown()
    threads.forEach { it.join() }
    assertEquals("Every report hears that the data is kept", 8, said.get())
    assertEquals(2, kept().size)

    // And again at the next start, when the app was closed before the file went.
    assertTrue(DamagedData.keepOnce(folder, live, now.plusDays(1)))
    assertEquals(2, kept().size)
  }

  @Test
  fun new_damage_is_kept_beside_the_first_and_never_over_it() {
    assertTrue(DamagedData.keepOnce(folder, live, now))
    val first = File(folder, "waypoint-2026-12-08-140509-damaged.db")

    // Another database, damaged later in the same second: restored, say, and then the disk failed again.
    live.writeBytes("damaged in another way".toByteArray())
    live.setLastModified(live.lastModified() + 60_000)
    assertTrue(DamagedData.keepOnce(folder, live, now))

    assertArrayEquals(damaged, first.readBytes())
    assertArrayEquals("damaged in another way".toByteArray(), File(folder, "waypoint-2026-12-08-140510-damaged.db").readBytes())
  }

  @Test
  fun a_file_that_cant_be_kept_says_so_and_leaves_nothing_half_made() {
    // The backups folder can't be made: something else has its name.
    val blocked = File(home, "blocked").apply { writeText("not a folder") }
    assertFalse(DamagedData.keepOnce(blocked, live, now))
    assertEquals("not a folder", blocked.readText())

    // The file was gone before it could be copied.
    assertFalse(DamagedData.keepOnce(folder, File(home, "databases/missing.db"), now))
    assertEquals(emptyList<String>(), kept())
    assertArrayEquals(damaged, live.readBytes())
  }

  @Test
  fun the_user_is_told_once_and_again_only_after_new_damage() {
    assertFalse(DamagedData.toTell(place))
    assertNull(DamagedData.emptiedAt(place))

    DamagedData.emptied(place, now)
    assertTrue(DamagedData.toTell(place))
    assertTrue("Still to tell after the app is closed and opened", DamagedData.toTell(place))
    DamagedData.told(place)
    assertFalse(DamagedData.toTell(place))
    assertEquals("The copies from before it still stay", now, DamagedData.emptiedAt(place))

    DamagedData.emptied(place, now.plusDays(2))
    assertTrue(DamagedData.toTell(place))
    assertEquals("The first time stays: copies made since are of the empty database", now, DamagedData.emptiedAt(place))

    DamagedData.restored(place)
    assertFalse(DamagedData.toTell(place))
    assertNull(DamagedData.emptiedAt(place))
  }

  @Test
  fun copies_from_before_the_damage_stay_until_a_restore_goes_in() {
    // Fourteen good copies, then the damage, then a copy of the empty database each day for three weeks.
    val good = (1L..14L).map { BackupFiles.name(now.minusDays(it)) }
    val empty = (1L..21L).map { BackupFiles.name(now.plusDays(it)) }
    val copies = BackupFiles.copies(good + empty)
    val later = now.plusDays(21)
    val usual = BackupFiles.toRemove(copies, later).map { it.name }.toSet()
    assertEquals("By the usual rules every copy from before the damage would be gone", good.toSet(), usual.intersect(good.toSet()))

    val cleared = BackupFiles.toRemove(copies, later).filter { DamagedData.mayClear(it.at, now) }.map { it.name }
    assertEquals(emptyList<String>(), cleared.filter { it in good })
    assertEquals("The copies of the empty database still go by the usual rules", usual - good.toSet(), cleared.toSet())

    // Once a restore has gone in there's no note left, and the usual rules are back.
    assertEquals(usual, BackupFiles.toRemove(copies, later).filter { DamagedData.mayClear(it.at, null) }.map { it.name }.toSet())
  }
}
