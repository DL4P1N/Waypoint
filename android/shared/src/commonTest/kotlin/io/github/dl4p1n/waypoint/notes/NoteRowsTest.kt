package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.data.NoteFolderEntity
import io.github.dl4p1n.waypoint.data.NoteRowData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDateTime

/** What the lists of notes and the folder list show, from made-up notes and folders: the Android app's NotesRowsTest. */
class NoteRowsTest {
  private fun folder(id: Long, name: String, parent: Long? = null, position: Int = 0) =
    NoteFolderEntity(id = id, name = name, parentId = parent, position = position, createdAt = "2026-12-01T09:00:00")

  private val folders = listOf(folder(1, "School"), folder(2, "Biology", parent = 1), folder(3, "Home", position = 1))

  private fun row(id: Long, title: String, head: String, folder: Long?) = NoteRowData(id, title, head, folder, "2026-12-08T10:00:00")

  private val ui =
    NoteRows.state(
      listOf(
        row(4, "Hike packing ideas", "# Hike packing ideas\n\n- Water, two bottles", null),
        row(3, "Cells", "Mitochondria", 2),
        row(2, "Week 1", "**Intro** to the class", 1),
        row(1, "Groceries", "", 99),
      ),
      NoteStore.tree(folders),
    )

  @Test
  fun allShowsEveryNoteWithItsDateFolderAndFirstLine() {
    val rows = NoteRows.rows(ui, Place.All, null)
    assertEquals(listOf(4L, 3L, 2L, 1L), rows.map { it.id })
    assertEquals("Dec 8  ·  Water, two bottles", rows[0].line)
    assertEquals("Dec 8  ·  Biology  ·  Mitochondria", rows[1].line)
    assertEquals("Dec 8  ·  School  ·  Intro to the class", rows[2].line)
    // A folder that's gone reads as Unfiled, and a note with no text shows just its date.
    assertEquals("Dec 8", rows[3].line)
  }

  @Test
  fun unfiledHoldsNotesWithNoFolderOrAFolderThatIsGone() {
    assertEquals(listOf(4L, 1L), NoteRows.rows(ui, Place.Unfiled, null).map { it.id })
    assertEquals(2, ui.counts[null])
    assertEquals(1, ui.counts[1L])
  }

  @Test
  fun aFolderShowsItsOwnNotesWithoutNamingItself() {
    val rows = NoteRows.rows(ui, Place.Folder(1), null)
    assertEquals(listOf(2L), rows.map { it.id })
    assertEquals("Dec 8  ·  Intro to the class", rows[0].line)
  }

  @Test
  fun aSearchInAFolderLooksInTheFoldersInsideIt() {
    assertEquals(listOf(3L, 2L), NoteRows.rows(ui, Place.Folder(1), setOf(3L, 2L, 4L)).map { it.id })
    assertEquals(listOf(4L), NoteRows.rows(ui, Place.All, setOf(4L)).map { it.id })
  }

  @Test
  fun labelsAndTitlesFollowThePc() {
    assertEquals("Unfiled  ·  1", ui.label("Unfiled", 1))
    assertEquals("Home", ui.label("Home", 0))
    assertEquals("All notes", ui.title(Place.All))
    assertEquals("Biology", ui.title(Place.Folder(2)))
    assertEquals("Notes", ui.title(Place.Folder(99)))
  }

  @Test
  fun theFolderTreePutsEachFolderUnderItsParent() {
    val tree = NoteStore.tree(folders + folder(5, "Lost", parent = 77))
    assertEquals(listOf("School" to 0, "Biology" to 1, "Home" to 0, "Lost" to 0), tree.map { it.folder.name to it.depth })
    assertEquals(setOf(1L, 2L), NoteStore.inside(folders, 1))
  }

  @Test
  fun thePickersLeaveOutWhereThingsAlreadyAre() {
    assertEquals(listOf("School", "Biology", "Home"), NoteRows.noteDestinations(ui, null).map { it.name })
    assertEquals(listOf("Unfiled", "School", "Home"), NoteRows.noteDestinations(ui, 2).map { it.name })
    // A folder can't go into itself, a folder inside it, or where it already is.
    assertEquals(listOf("Home"), NoteRows.folderDestinations(ui, 1).map { it.name })
    assertEquals(listOf("Top level", "Home"), NoteRows.folderDestinations(ui, 2).map { it.name })
    assertEquals(null, NoteRows.knownFolder(ui, 99))
  }

  @Test
  fun daysReadAsAndroidWritesThem() {
    assertEquals("Jan 31", NoteRows.day(LocalDateTime(2027, 1, 31, 8, 0)))
    assertEquals("Dec 8", NoteRows.day(LocalDateTime(2026, 12, 8, 23, 59)))
  }

  @Test
  fun theNewestNoteAndTheCountMatchTheFullList() {
    for (place in listOf(Place.All, Place.Unfiled, Place.Folder(1), Place.Folder(2), Place.Folder(3))) {
      val rows = NoteRows.rows(ui, place, null)
      assertEquals(rows.firstOrNull(), NoteRows.newest(ui, place), place.toString())
      assertEquals(rows.size, NoteRows.count(ui, place), place.toString())
    }
    assertEquals(null, NoteRows.newest(NotesState(), Place.All))
  }
}
