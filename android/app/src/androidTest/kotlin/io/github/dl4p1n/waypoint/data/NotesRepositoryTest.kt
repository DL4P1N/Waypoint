package io.github.dl4p1n.waypoint.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Notes and folders against a real Room database in memory, with a fixed clock. */
@RunWith(AndroidJUnit4::class)
class NotesRepositoryTest {
  private val now = LocalDateTime.of(2026, 12, 8, 14, 5, 9)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: NotesRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = NotesRepository(db, Now { now })
  }

  @After fun close() = db.close()

  @Test
  fun a_new_note_is_saved_with_its_text_exactly_and_a_uid() = runTest {
    val body = "# Made up trip\r\n\r\n- Water, two bottles\r\n- Trail mix  \r\n"
    val id = repo.create("Made up trip", body, null)

    val note = repo.find(id)!!
    assertEquals(body, note.body)
    assertEquals("Made up trip", note.title)
    assertEquals("2026-12-08T14:05:09", note.createdAt)
    assertTrue(note.uid.isNotEmpty())
    assertTrue(note.changedAt.endsWith("Z"))
  }

  @Test
  fun a_note_with_no_title_takes_its_first_line() = runTest {
    val id = repo.create("", "Bring snacks\nand a map", null)
    assertEquals("Bring snacks", repo.find(id)!!.title)
  }

  @Test
  fun save_changes_the_text_and_keeps_the_uid() = runTest {
    val id = repo.create("Made up", "One", null)
    val uid = repo.find(id)!!.uid

    assertTrue(repo.save(id, "Made up", "Two"))

    val note = repo.find(id)!!
    assertEquals("Two", note.body)
    assertEquals(uid, note.uid)
    assertEquals("2026-12-08T14:05:09", note.editedAt)
  }

  @Test
  fun the_open_note_never_saves_over_a_change_that_came_in_meanwhile() = runTest {
    val folder = repo.createFolder("Made up class", null).id
    val id = repo.create("Shopping", "Buy milk", folder)
    // The PC's change comes in through sync while the note is open.
    assertTrue(repo.save(id, "Shopping", "Buy milk and bread"))

    val kept = repo.save(id, "Shopping", "Buy milk and eggs", loadedTitle = "Shopping", loadedBody = "Buy milk")!!

    assertTrue(kept.copy)
    assertEquals("Buy milk and eggs", repo.find(id)!!.body)
    val copy = repo.observeRows().first().single { it.id != id }
    assertEquals("Shopping (edited elsewhere)", copy.title)
    assertEquals("Buy milk and bread", repo.find(copy.id)!!.body)
    assertEquals(folder, copy.folderId)

    // Only the title changed here, so the text that came in stays, with no copy.
    assertTrue(repo.save(id, "Shopping", "Buy milk, eggs and tea"))
    val next = repo.save(id, "Saturday", "Buy milk and eggs", loadedTitle = "Shopping", loadedBody = "Buy milk and eggs")!!
    assertFalse(next.copy)
    assertEquals("Buy milk, eggs and tea", next.body)
    assertEquals("Saturday", repo.find(id)!!.title)
    assertEquals("Buy milk, eggs and tea", repo.find(id)!!.body)
    assertEquals(2, repo.observeRows().first().size)

    assertNull(repo.save(42, "Gone", "Text", loadedTitle = "Gone", loadedBody = ""))
  }

  @Test
  fun save_says_so_when_the_note_is_gone() = runTest {
    assertFalse(repo.save(42, "Gone", "Text"))
  }

  @Test
  fun delete_leaves_a_tombstone_and_undo_brings_the_same_note_back() = runTest {
    val id = repo.create("Made up list", "Milk", null)
    val uid = repo.find(id)!!.uid

    val deleted = repo.delete(id)!!
    assertNull(repo.find(id))
    assertEquals(listOf(uid), db.tombstones().forTable("notes").map { it.uid })

    repo.restore(deleted)
    val back = repo.find(id)!!
    assertEquals(uid, back.uid)
    assertEquals("Milk", back.body)
    assertTrue(db.tombstones().forTable("notes").isEmpty())
  }

  @Test
  fun search_finds_words_in_the_title_or_text_any_case() = runTest {
    val trip = repo.create("Made up trip", "Water bottles", null)
    val shop = repo.create("Shopping", "Trail MIX", null)
    repo.create("Other", "Nothing", null)

    assertEquals(setOf(trip), repo.searchIds("TRIP"))
    assertEquals(setOf(shop), repo.searchIds(" mix "))
  }

  @Test
  fun folders_nest_and_names_are_checked() = runTest {
    val school = repo.createFolder("School", null)
    assertNull(school.problem)
    val bio = repo.createFolder("Biology", school.id)
    assertNull(bio.problem)

    assertEquals("A folder needs a name.", repo.createFolder("  ", null).problem)
    assertEquals("There's already a folder called school here.", repo.createFolder("school", null).problem)
    assertNull(repo.createFolder("Biology", null).problem)

    val tree = repo.observeFolders().first()
    assertEquals(listOf("School" to 0, "Biology" to 1, "Biology" to 0), tree.map { it.folder.name to it.depth })
  }

  @Test
  fun moving_a_note_says_where_it_was_so_undo_can_move_it_back() = runTest {
    val folder = repo.createFolder("Made up class", null).id
    val id = repo.create("Notes", "Text", null)

    val moved = repo.move(id, folder)!!
    assertNull(moved.from)
    assertEquals(folder, repo.find(id)!!.folderId)
    assertNull(repo.move(id, folder))

    repo.move(id, moved.from)
    assertNull(repo.find(id)!!.folderId)
  }

  @Test
  fun a_folder_never_moves_into_itself() = runTest {
    val outer = repo.createFolder("Outer", null).id
    val inner = repo.createFolder("Inner", outer).id

    assertFalse(repo.moveFolderInto(outer, inner))
    assertTrue(repo.moveFolderInto(inner, null))
    assertEquals(listOf("Outer" to 0, "Inner" to 0), repo.observeFolders().first().map { it.folder.name to it.depth })
  }

  @Test
  fun deleting_a_folder_keeps_its_notes_and_undo_puts_everything_back() = runTest {
    val outer = repo.createFolder("Outer", null).id
    val folder = repo.createFolder("Made up class", outer).id
    val inside = repo.createFolder("Week 1", folder).id
    val note = repo.create("Lecture", "Text", folder)
    val folderUid = db.noteFolders().find(folder)!!.uid

    assertNull(repo.deleteFolder(folder, NotesInFolder.Refuse))
    val deleted = repo.deleteFolder(folder, NotesInFolder.MoveToParent)!!

    assertEquals(outer, repo.find(note)!!.folderId)
    assertEquals(outer, db.noteFolders().find(inside)!!.parentId)
    assertEquals(listOf(folderUid), db.tombstones().forTable("note_folders").map { it.uid })

    repo.restoreFolder(deleted)
    assertEquals(folder, repo.find(note)!!.folderId)
    assertEquals(folder, db.noteFolders().find(inside)!!.parentId)
    assertEquals(folderUid, db.noteFolders().find(folder)!!.uid)
    assertTrue(db.tombstones().forTable("note_folders").isEmpty())
  }

  @Test
  fun deleting_a_folder_to_unfiled_moves_its_notes_out() = runTest {
    val folder = repo.createFolder("Made up club", null).id
    val note = repo.create("Minutes", "Text", folder)

    val deleted = repo.deleteFolder(folder, NotesInFolder.MoveToUnfiled)
    assertNotNull(deleted)
    assertEquals(1, deleted!!.noteCount)
    assertNull(repo.find(note)!!.folderId)
  }

  @Test
  fun a_restored_note_is_stamped_again() = runTest {
    val id = repo.create("Made up", "Text", null)
    val deleted = repo.delete(id)!!
    repo.restore(deleted.copy(changedAt = "2000-01-01T00:00:00.000Z"))
    assertNotEquals("2000-01-01T00:00:00.000Z", repo.find(id)!!.changedAt)
  }
}
