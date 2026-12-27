package io.github.dl4p1n.waypoint.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.backup.BackupFiles
import io.github.dl4p1n.waypoint.backup.BackupWords
import io.github.dl4p1n.waypoint.backup.Backups
import io.github.dl4p1n.waypoint.backup.DatabaseCopy
import io.github.dl4p1n.waypoint.backup.FileDatabase
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings, Backup lists the copies on the phone and restores one after a plain question. */
@RunWith(AndroidJUnit4::class)
class BackupSectionTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun a_copy_on_the_phone_is_restored_after_a_plain_question() {
    // A copy is made from a database in a file.
    val fileDb = FileDatabase.open(context, "look-backup-test.db")
    val now = LocalDateTime.of(2026, 12, 8, 9, 0)
    val repo = TodoRepository(fileDb, Now { now })
    val folder = File(context.cacheDir, "section-test-copies").apply { deleteRecursively() }
    try {
      runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", now.toLocalDate())) }
      folder.mkdirs()
      val name = BackupFiles.name(now.minusDays(1))
      DatabaseCopy.write(fileDb, File(folder, name), Instant.parse("2026-12-07T09:00:00Z"), "test")
      runBlocking { repo.add(Item(0, ItemKind.Task, "Made up later errand", now.toLocalDate())) }
      val backups = Backups(context, fileDb, Now { now }, folder, context.getSharedPreferences("section-test", Context.MODE_PRIVATE))
      compose.setContent { WaypointTheme { BackupSection(backups, CoroutineScope(Dispatchers.Main)) } }

      compose.onNodeWithText(BackupWords.BACK_UP_NOW).assertExists()
      compose.onNodeWithText(BackupWords.RESTORE).assertExists()
      compose.onNodeWithText("Monday, Dec 7 at 9:00 AM").assertExists()
      compose.onNodeWithTag(BackupTags.copy(name)).performClick()

      compose.waitUntil(5_000) { compose.onAllNodes(hasText(BackupWords.replaceEverything("Monday, Dec 7 at 9:00 AM"))).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithText(BackupWords.SAFETY_NOTE).assertExists()
      // This phone isn't paired, so there are no other devices to say anything about.
      compose.onNodeWithText(BackupWords.OTHER_DEVICES).assertDoesNotExist()
      compose.onNode(hasText(BackupWords.RESTORE_CONFIRM) and hasAnyAncestor(hasTestTag(BackupTags.CONFIRM))).performClick()

      compose.waitUntil(10_000) { compose.onAllNodes(hasText(BackupWords.RESTORED)).fetchSemanticsNodes().isNotEmpty() }
      assertEquals("Made up errand", runBlocking { repo.find(1)?.title })
      assertNull(runBlocking { repo.find(2) })
      compose.onNodeWithText("Tuesday, Dec 8 at 9:00 AM (before a restore)").assertExists()
    } finally {
      fileDb.close()
      context.deleteDatabase("look-backup-test.db")
      folder.deleteRecursively()
    }
  }

  @Test
  fun a_paired_phone_is_told_the_other_devices_follow_before_it_restores() {
    val fileDb = FileDatabase.open(context, "look-backup-paired-test.db")
    val now = LocalDateTime.of(2026, 12, 8, 9, 0)
    val repo = TodoRepository(fileDb, Now { now })
    val folder = File(context.cacheDir, "section-test-paired-copies").apply { deleteRecursively() }
    try {
      runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", now.toLocalDate())) }
      folder.mkdirs()
      val name = BackupFiles.name(now.minusDays(1))
      DatabaseCopy.write(fileDb, File(folder, name), Instant.parse("2026-12-07T09:00:00Z"), "test")
      // Paired, as the identity file says it: a made-up device id.
      val backups = Backups(context, fileDb, Now { now }, folder, context.getSharedPreferences("section-test", Context.MODE_PRIVATE), syncDevice = { "77d0e1aa-made-up" })
      compose.setContent { WaypointTheme { BackupSection(backups, CoroutineScope(Dispatchers.Main)) } }

      compose.onNodeWithTag(BackupTags.copy(name)).performClick()
      compose.waitUntil(5_000) { compose.onAllNodes(hasText(BackupWords.replaceEverything("Monday, Dec 7 at 9:00 AM"))).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithTag(BackupTags.OTHER_DEVICES).assertExists()
      compose.onNodeWithText(BackupWords.OTHER_DEVICES).assertExists()
      compose.onNodeWithText(BackupWords.SAFETY_NOTE).assertExists()
      // Nothing is restored: the question was all this looks at.
      assertEquals("Made up errand", runBlocking { repo.find(1)?.title })
    } finally {
      fileDb.close()
      context.deleteDatabase("look-backup-paired-test.db")
      folder.deleteRecursively()
    }
  }
}
