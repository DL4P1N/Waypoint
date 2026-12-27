package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime

/**
 * The open note and the Notes pages' model on a real database, on the iPhone simulator and the JVM: autosave after a
 * pause and on close, a new note made only once something's typed, delete and move with Undo, and the pages.
 */
class NoteEditorModelTest {
  private val now = LocalDateTime(2026, 12, 8, 14, 5, 9)

  /** What the screen's editor holds: the test types into it. */
  private class Typed(var text: String = "")

  @Test
  fun typingSavesOnceItStops() = withModel { store, notes, _ ->
    val id = store.create("Made up", "One", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    assertEquals("Made up", editor.state.value.title)
    assertEquals("One", editor.state.value.body)
    val typed = Typed(editor.state.value.body)
    editor.attach { typed.text }

    typed.text = "One t"
    editor.changed()
    typed.text = "One two"
    editor.changed()
    assertFalse(editor.state.value.saved)
    editor.saving!!.join()
    assertEquals("One two", store.find(id)!!.body)
    assertTrue(editor.state.value.saved)

    editor.changeTitle("Made up\nagain")
    editor.saving!!.join()
    assertEquals("Made up again", store.find(id)!!.title)
  }

  @Test
  fun aNewNoteIsMadeOnlyOnceSomethingIsTyped() = withModel { store, notes, ui ->
    val folder = store.createFolder("Made up class", null).id
    notes.openPlace(Place.Folder(folder))
    val editor = notes.newNote()
    editor.awaitLoaded()
    val typed = Typed()
    editor.attach { typed.text }

    editor.close()?.join()
    assertTrue(store.observeRows().first().isEmpty())

    val again = notes.newNote()
    again.awaitLoaded()
    again.attach { typed.text }
    typed.text = "Bring a calculator\nand pencils"
    again.changed()
    notes.back()
    // Closing saves at once, without waiting for the pause.
    again.saving?.join()
    val row = ui.first { it.rows.isNotEmpty() }.rows.single()
    assertEquals("Bring a calculator", row.title)
    assertEquals(folder, row.folderId)
    assertNull(notes.editor.value)
    assertEquals(Place.Folder(folder), notes.place.value)
  }

  @Test
  fun closingSavesWhatWasTyped() = withModel { store, notes, _ ->
    val id = store.create("Made up", "One", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val typed = Typed("One")
    editor.attach { typed.text }
    typed.text = "One and more"
    editor.changed()
    assertNotNull(editor.close()).join()
    assertEquals("One and more", store.find(id)!!.body)
  }

  @Test
  fun deleteSavesFirstAndUndoBringsItBack() = withModel { store, notes, _ ->
    val id = store.create("Made up list", "Milk", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val typed = Typed("Milk")
    editor.attach { typed.text }
    typed.text = "Milk and eggs"
    editor.changed()
    var closed = false
    editor.delete { closed = true }.join()
    assertTrue(closed)
    assertNull(store.find(id))
    // Nothing still waiting saves it again.
    assertNull(editor.close())

    val bar = notes.bar.value!!
    assertEquals("Deleted Made up list", bar.text)
    notes.undo()
    eventually { store.find(id) != null }
    assertEquals("Milk and eggs", store.find(id)!!.body)
    assertNull(notes.bar.value)
  }

  @Test
  fun aNoteDeletedElsewhereIsKeptAsANewOne() = withModel { store, notes, _ ->
    val id = store.create("Made up", "One", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val typed = Typed("One")
    editor.attach { typed.text }
    store.delete(id)
    typed.text = "One, still typing"
    editor.save()
    assertTrue(editor.id != id)
    assertEquals("One, still typing", store.find(editor.id)!!.body)
  }

  @Test
  fun aNoteChangedElsewhereWhileOpenKeepsBothVersions() = withModel { store, notes, _ ->
    val id = store.create("Shopping", "Buy milk", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val typed = Typed("Buy milk")
    editor.attach { typed.text }
    // The PC's change comes in through sync while the note is still open here.
    store.save(id, "Shopping", "Buy milk and bread")
    typed.text = "Buy milk and eggs"
    editor.save()

    assertEquals("Buy milk and eggs", store.find(id)!!.body)
    val copy = store.observeRows().first().single { it.id != id }
    assertEquals("Shopping (edited elsewhere)", copy.title)
    assertEquals("Buy milk and bread", store.find(copy.id)!!.body)

    // Saving again makes no second copy.
    typed.text = "Buy milk, eggs and tea"
    editor.save()
    assertEquals("Buy milk, eggs and tea", store.find(id)!!.body)
    assertEquals(2, store.observeRows().first().size)
  }

  @Test
  fun aNoteChangedElsewhereWhileOpenShowsWhatCameIn() = withModel { store, notes, _ ->
    val id = store.create("Shopping", "Buy milk", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val typed = Typed("Buy milk")
    editor.attach { typed.text }
    val load = editor.state.value.load
    store.save(id, "Shopping", "Buy milk and bread")
    // Only the title changed here, so the text that came in stays, and the editor shows it.
    editor.changeTitle("Saturday shopping")
    editor.save()

    val note = store.find(id)!!
    assertEquals("Saturday shopping", note.title)
    assertEquals("Buy milk and bread", note.body)
    assertEquals(1, store.observeRows().first().size)
    assertEquals("Buy milk and bread", editor.state.value.body)
    assertEquals(load + 1, editor.state.value.load)

    // What's typed next is typed over the text that came in, so nothing is kept twice.
    typed.text = "Buy milk and bread, and eggs"
    editor.save()
    assertEquals("Buy milk and bread, and eggs", store.find(id)!!.body)
    assertEquals(1, store.observeRows().first().size)
  }

  @Test
  fun aTitleChangedElsewhereStaysWhenOnlyTheTextChangedHere() = withModel { store, notes, _ ->
    val id = store.create("Shopping", "Buy milk", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val typed = Typed("Buy milk")
    editor.attach { typed.text }
    store.save(id, "Saturday shopping", "Buy milk")
    typed.text = "Buy milk and eggs"
    editor.save()

    val note = store.find(id)!!
    assertEquals("Saturday shopping", note.title)
    assertEquals("Buy milk and eggs", note.body)
    assertEquals("Saturday shopping", editor.state.value.title)
    assertEquals(1, store.observeRows().first().size)
  }

  @Test
  fun aNoteThatIsGoneSaysSo() = withModel { _, notes, _ ->
    val editor = notes.openNote(42)
    editor.awaitLoaded()
    assertTrue(editor.state.value.gone)
  }

  @Test
  fun moveSaysSoAndUndoMovesItBack() = withModel { store, notes, _ ->
    val folder = store.createFolder("Made up class", null).id
    val id = store.create("Lecture", "Text", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    editor.attach { "Text" }
    editor.move(folder, "Made up class").join()
    assertEquals(folder, store.find(id)!!.folderId)
    assertEquals(folder, editor.state.value.folderId)
    assertEquals("Moved Lecture to Made up class", notes.bar.value!!.text)

    val undo = notes.bar.value!!.undo!!
    undo()
    assertNull(store.find(id)!!.folderId)
    assertNull(editor.state.value.folderId)
  }

  @Test
  fun showMarkdownLoadsTheSameTextAgain() = withModel { store, notes, _ ->
    val id = store.create("Made up", "**Bold**", null)
    val editor = notes.openNote(id)
    editor.awaitLoaded()
    val load = editor.state.value.load
    editor.attach { "**Bold** words" }
    editor.toggleMarkdown()
    assertTrue(editor.state.value.raw)
    assertEquals("**Bold** words", editor.state.value.body)
    assertEquals(load + 1, editor.state.value.load)
  }

  @Test
  fun thePagesAndTheFolderChanges() = withModel { store, notes, _ ->
    assertNull(answer { notes.newFolder("School", null, it) })
    assertEquals("There's already a folder called school here.", answer { notes.newFolder("school", null, it) })
    val school = store.observeFolders().first().single().folder

    val note = store.create("Lecture", "Text", school.id)
    assertTrue(notes.openPlaceNamed("school"))
    assertEquals(Place.Folder(school.id), notes.place.value)
    assertTrue(notes.openNoteTitled("lecture"))
    assertEquals(note, notes.editor.value!!.id)
    assertTrue(notes.back())
    assertTrue(notes.back())
    assertNull(notes.place.value)
    assertFalse(notes.back())
    assertFalse(notes.openPlaceNamed("Nowhere"))

    val asked = CompletableDeferred<Int>()
    notes.deleteFolderOrAsk(school.id, "School") { asked.complete(it) }
    assertEquals(1, asked.await())
    notes.deleteFolder(school.id, "School", NotesInFolder.MoveToUnfiled)
    val bar = notes.bar.first { it != null }!!
    assertEquals("Deleted the folder School. Its notes were kept.", bar.text)
    assertNull(store.find(note)!!.folderId)
    notes.undo()
    eventually { store.find(note)!!.folderId == school.id }
  }

  @Test
  fun savedSpotsOpenOverTheFoldersAndBackCloses() = withModel { store, notes, _ ->
    notes.openSpots()
    assertTrue(notes.spotsOpen.value)
    // A note opened from Home or Find is over it, and closing that one leaves it showing.
    notes.openNote(store.create("Lecture", "Text", null))
    assertTrue(notes.back())
    assertTrue(notes.spotsOpen.value)
    assertTrue(notes.back())
    assertFalse(notes.spotsOpen.value)
    assertFalse(notes.back())

    // One page at a time: a place takes its spot, and it takes a place's.
    assertTrue(notes.openPlaceNamed("saved spots"))
    assertTrue(notes.spotsOpen.value)
    notes.openPlace(Place.All)
    assertFalse(notes.spotsOpen.value)
    notes.openSpots()
    assertNull(notes.place.value)
  }

  @Test
  fun aSearchFindsNotesByWords() = withModel { store, notes, _ ->
    val trip = store.create("Made up trip", "Water bottles", null)
    store.create("Shopping", "Trail mix", null)
    notes.openPlace(Place.All)
    notes.setSearch("WATER")
    assertEquals(setOf(trip), notes.matches.first { it != null })
    val ui = notes.state.first { it.rows.size == 2 }
    assertEquals(listOf(trip), notes.rows(ui, Place.All, notes.matches.value).map { it.id })
    notes.openPlace(Place.Unfiled)
    assertEquals("", notes.search.value)
    assertNull(notes.matches.first { it == null })
  }

  /** What a change's callback was told: a problem, or null when it was done. */
  private suspend fun answer(start: ((String?) -> Unit) -> Unit): String? {
    val told = CompletableDeferred<String?>()
    start { told.complete(it) }
    return told.await()
  }

  /** Waits for a change made in the background to land, for up to 5 seconds. */
  private suspend fun eventually(check: suspend () -> Boolean) {
    repeat(500) {
      if (check()) return
      delay(10)
    }
    assertTrue(check(), "It never happened.")
  }

  private fun withModel(block: suspend (NoteStore, NotesModel, kotlinx.coroutines.flow.Flow<NotesState>) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        try {
          val store = NoteStore(db) { now }
          val notes = NotesModel(store, scope, pause = 50)
          block(store, notes, notes.state)
        } finally {
          // Wait for work under way to stop before the database closes (see BudgetModelTest).
          scope.coroutineContext.job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
