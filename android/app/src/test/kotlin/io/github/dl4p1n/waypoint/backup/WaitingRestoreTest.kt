package io.github.dl4p1n.waypoint.backup

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The moves that put a waiting restore in place at the app's start (a restore over damaged data). Cut short at any
 * point, the app's database is the old one or the whole restore, never a mix. The files are made-up bytes: whether
 * one is a whole database is asked of the device's own SQLite, which DamagedRestoreTest covers.
 */
class WaitingRestoreTest {
  private val home: File = Files.createTempDirectory("waypoint-waiting-test").toFile()
  private val live = File(home, "databases/waypoint.db")
  private val waiting = File(home, "no_backup/waypoint.db" + StagedRestore.ENDING)
  private val old = "the damaged data".toByteArray()
  private val restored = "the whole restore".toByteArray()

  init {
    live.parentFile!!.mkdirs()
    waiting.parentFile!!.mkdirs()
    live.writeBytes(old)
  }

  @After
  fun cleanUp() {
    home.deleteRecursively()
  }

  @Test
  fun nothing_waiting_changes_nothing() {
    assertFalse(WaitingRestore.putInPlace(waiting, live) { true })
    assertArrayEquals(old, live.readBytes())
  }

  @Test
  fun a_waiting_restore_takes_the_old_files_place_and_the_old_log_never_reaches_it() {
    waiting.writeBytes(restored)
    val beside = StagedRestore.BESIDE.map { File(live.path + it).apply { writeText("left by the old file") } }
    assertTrue(WaitingRestore.putInPlace(waiting, live) { true })
    assertArrayEquals(restored, live.readBytes())
    assertFalse(waiting.exists())
    assertEquals(emptyList<File>(), beside.filter { it.exists() })
    assertFalse("Once in, a start changes nothing more", WaitingRestore.putInPlace(waiting, live) { true })
    assertArrayEquals(restored, live.readBytes())
  }

  @Test
  fun one_that_was_still_being_named_is_cleared_away() {
    val partial = File(waiting.path + ".partial").apply { writeBytes(restored) }
    assertFalse(WaitingRestore.putInPlace(waiting, live) { true })
    assertFalse(partial.exists())
    assertArrayEquals(old, live.readBytes())
  }

  @Test
  fun one_that_isnt_whole_is_dropped_and_the_old_data_stays() {
    waiting.writeBytes(restored.copyOf(4))
    val log = File(live.path + "-wal").apply { writeText("the old file's log") }
    assertFalse(WaitingRestore.putInPlace(waiting, live) { false })
    assertFalse(waiting.exists())
    assertArrayEquals(old, live.readBytes())
    assertTrue("The old file keeps its log", log.exists())
  }

  @Test
  fun it_goes_in_even_when_the_old_file_is_already_gone() {
    // Android deleted the damaged database itself in the meantime, or the start before this one was cut short.
    live.delete()
    waiting.writeBytes(restored)
    assertTrue(WaitingRestore.putInPlace(waiting, live) { true })
    assertArrayEquals(restored, live.readBytes())
  }
}
