package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime

/**
 * Notes' shared writes on the database opened as the iPhone opens it (bundled SQLite), on the iPhone simulator and
 * the JVM: the same cases as the Android app's NotesRepositoryTest, so both phones leave the same rows.
 */
class NoteStoreTest {
  private val now = LocalDateTime(2026, 12, 8, 14, 5, 9)

  @Test
  fun aNewNoteIsSavedWithItsTextExactlyAndAUid() = withStore { _, store ->
    val body = "# Made up trip\r\n\r\n- Water, two bottles\r\n- Trail mix  \r\n"
    val id = store.create("Made up trip", body, null)

    val note = store.find(id)!!
    assertEquals(body, note.body)
    assertEquals("Made up trip", note.title)
    assertEquals("2026-12-08T14:05:09", note.createdAt)
    assertEquals("2026-12-08T14:05:09", note.editedAt)
    assertNull(note.folderId)
    assertTrue(note.uid.isNotEmpty())
    assertTrue(note.changedAt.endsWith("Z"))
  }

  @Test
  fun aNoteWithNoTitleTakesItsFirstLine() = withStore { _, store ->
    val id = store.create("", "Bring snacks\nand a map", null)
    assertEquals("Bring snacks", store.find(id)!!.title)
    assertEquals("Untitled note", store.find(store.create(" ", "  ", null))!!.title)
  }

  @Test
  fun aNewNoteInAFolderThatIsGoneIsUnfiled() = withStore { _, store ->
    assertNull(store.find(store.create("Made up", "Text", 77))!!.folderId)
  }

  @Test
  fun saveChangesTheTextAndKeepsTheUid() = withStore { _, store ->
    val id = store.create("Made up", "One", null)
    val uid = store.find(id)!!.uid

    assertTrue(store.save(id, "Made up", "Two"))

    val note = store.find(id)!!
    assertEquals("Two", note.body)
    assertEquals(uid, note.uid)
    assertEquals("2026-12-08T14:05:09", note.editedAt)
    assertTrue(store.save(id, "", "First line\nmore"))
    assertEquals("First line", store.find(id)!!.title)
  }

  @Test
  fun saveSaysSoWhenTheNoteIsGone() = withStore { _, store -> assertFalse(store.save(42, "Gone", "Text")) }

  @Test
  fun deleteLeavesATombstoneAndUndoBringsTheSameNoteBack() = withStore { db, store ->
    val id = store.create("Made up list", "Milk", null)
    val uid = store.find(id)!!.uid

    val deleted = store.delete(id)!!
    assertNull(store.find(id))
    assertEquals(listOf(uid), db.tombstones().forTable("notes").map { it.uid })

    store.restore(deleted)
    val back = store.find(id)!!
    assertEquals(uid, back.uid)
    assertEquals("Milk", back.body)
    assertTrue(db.tombstones().forTable("notes").isEmpty())
  }

  @Test
  fun aRestoredNoteIsStampedAgain() = withStore { _, store ->
    val id = store.create("Made up", "Text", null)
    val deleted = store.delete(id)!!
    store.restore(deleted.copy(changedAt = "2000-01-01T00:00:00.000Z"))
    assertNotEquals("2000-01-01T00:00:00.000Z", store.find(id)!!.changedAt)
  }

  @Test
  fun searchFindsWordsInTheTitleOrTextAnyCase() = withStore { _, store ->
    val trip = store.create("Made up trip", "Water bottles", null)
    val shop = store.create("Shopping", "Trail MIX", null)
    store.create("Other", "Nothing", null)

    assertEquals(setOf(trip), store.searchIds("TRIP"))
    assertEquals(setOf(shop), store.searchIds(" mix "))
  }

  @Test
  fun foldersNestAndNamesAreChecked() = withStore { _, store ->
    val school = store.createFolder("School", null)
    assertNull(school.problem)
    assertNull(store.createFolder("Biology", school.id).problem)

    assertEquals("A folder needs a name.", store.createFolder("  ", null).problem)
    assertEquals("There's already a folder called school here.", store.createFolder("school", null).problem)
    assertEquals("That folder is gone.", store.createFolder("Inside", 99).problem)
    assertNull(store.createFolder("Biology", null).problem)

    val tree = store.observeFolders().first()
    assertEquals(listOf("School" to 0, "Biology" to 1, "Biology" to 0), tree.map { it.folder.name to it.depth })

    assertNull(store.renameFolder(school.id, "Classes").problem)
    assertEquals("There's already a folder called biology here.", store.renameFolder(school.id, "biology").problem)
    assertEquals("Classes", store.observeFolders().first()[0].folder.name)
  }

  @Test
  fun movingANoteSaysWhereItWasSoUndoCanMoveItBack() = withStore { _, store ->
    val folder = store.createFolder("Made up class", null).id
    val id = store.create("Notes", "Text", null)

    val moved = store.move(id, folder)!!
    assertNull(moved.from)
    assertEquals(folder, store.find(id)!!.folderId)
    assertNull(store.move(id, folder))
    assertNull(store.move(id, 99))

    store.move(id, moved.from)
    assertNull(store.find(id)!!.folderId)
  }

  @Test
  fun aFolderNeverMovesIntoItself() = withStore { _, store ->
    val outer = store.createFolder("Outer", null).id
    val inner = store.createFolder("Inner", outer).id

    assertFalse(store.moveFolderInto(outer, inner))
    assertTrue(store.moveFolderInto(inner, null))
    assertEquals(listOf("Outer" to 0, "Inner" to 0), store.observeFolders().first().map { it.folder.name to it.depth })
  }

  @Test
  fun deletingAFolderKeepsItsNotesAndUndoPutsEverythingBack() = withStore { db, store ->
    val outer = store.createFolder("Outer", null).id
    val folder = store.createFolder("Made up class", outer).id
    val inside = store.createFolder("Week 1", folder).id
    val note = store.create("Lecture", "Text", folder)
    val folderUid = db.noteFolders().find(folder)!!.uid

    assertEquals(1, store.countNotesIn(folder))
    assertNull(store.deleteFolder(folder, NotesInFolder.Refuse))
    val deleted = store.deleteFolder(folder, NotesInFolder.MoveToParent)!!

    assertEquals(outer, store.find(note)!!.folderId)
    assertEquals(outer, db.noteFolders().find(inside)!!.parentId)
    assertEquals(listOf(folderUid), db.tombstones().forTable("note_folders").map { it.uid })

    store.restoreFolder(deleted)
    assertEquals(folder, store.find(note)!!.folderId)
    assertEquals(folder, db.noteFolders().find(inside)!!.parentId)
    assertEquals(folderUid, db.noteFolders().find(folder)!!.uid)
    assertTrue(db.tombstones().forTable("note_folders").isEmpty())
  }

  @Test
  fun deletingAFolderToUnfiledMovesItsNotesOut() = withStore { _, store ->
    val folder = store.createFolder("Made up club", null).id
    val note = store.create("Minutes", "Text", folder)

    val deleted = assertNotNull(store.deleteFolder(folder, NotesInFolder.MoveToUnfiled))
    assertEquals(1, deleted.noteCount)
    assertNull(store.find(note)!!.folderId)
  }

  @Test
  fun theDemoNotesGoInTheirFolders() = withStore { _, store ->
    store.insertDemo(NotesDemo.demo(now.date))
    val ui = NoteRows.state(store.observeRows().first(), store.observeFolders().first())
    assertEquals(listOf("School" to 0, "Biology" to 1, "Home" to 0), ui.folders.map { it.folder.name to it.depth })
    assertEquals("Gift ideas for the book club swap", ui.rows.first().title)
    val school = ui.folders.first { it.folder.name == "School" }.folder.id
    assertEquals(listOf("Study plan"), NoteRows.rows(ui, Place.Folder(school), null).map { it.title })
    assertEquals(2, ui.counts[null])
  }

  @Test
  fun notesLastAcrossOpenings() {
    val place = databaseTestPlace() ?: return
    runBlocking {
      val first = waypointDatabaseBuilder(place).build()
      try {
        NoteStore(first) { now }.create("Kept", "For next time", null)
      } finally {
        first.close()
      }
      val second = waypointDatabaseBuilder(place).build()
      try {
        assertEquals(listOf("Kept"), NoteStore(second) { now }.observeRows().first().map { it.title })
      } finally {
        second.close()
      }
    }
  }

  private fun withStore(block: suspend (WaypointDatabase, NoteStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, NoteStore(db) { now }) }
    } finally {
      db.close()
    }
  }
}
