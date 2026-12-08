package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.data.NoteFolderEntity
import io.github.dl4p1n.waypoint.data.NoteRowData
import io.github.dl4p1n.waypoint.data.NotesRepository
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the lists of notes and the folder list show, from made-up notes and folders. */
class NotesRowsTest {
  private fun folder(id: Long, name: String, parent: Long? = null, position: Int = 0) =
    NoteFolderEntity(id = id, name = name, parentId = parent, position = position, createdAt = "2026-12-01T09:00:00")

  private val folders = listOf(folder(1, "School"), folder(2, "Biology", parent = 1), folder(3, "Home", position = 1))

  private fun row(id: Long, title: String, head: String, folder: Long?) = NoteRowData(id, title, head, folder, "2026-12-08T10:00:00")

  private val ui =
    NotesUi(
      folders = NotesRepository.tree(folders),
      rows =
        listOf(
          row(4, "Hike packing ideas", "# Hike packing ideas\n\n- Water, two bottles", null),
          row(3, "Cells", "Mitochondria", 2),
          row(2, "Week 1", "**Intro** to the class", 1),
          row(1, "Groceries", "", 99),
        ),
      loaded = true,
    )

  @Test
  fun all_shows_every_note_with_its_date_folder_and_first_line() {
    val rows = NotesViewModel.rows(ui, Place.All, null)
    assertEquals(listOf(4L, 3L, 2L, 1L), rows.map { it.id })
    assertEquals("Dec 8  ·  Water, two bottles", rows[0].line)
    assertEquals("Dec 8  ·  Biology  ·  Mitochondria", rows[1].line)
    assertEquals("Dec 8  ·  School  ·  Intro to the class", rows[2].line)
    // A folder that's gone reads as Unfiled, and a note with no text shows just its date.
    assertEquals("Dec 8", rows[3].line)
  }

  @Test
  fun unfiled_holds_notes_with_no_folder_or_a_folder_that_is_gone() {
    assertEquals(listOf(4L, 1L), NotesViewModel.rows(ui, Place.Unfiled, null).map { it.id })
  }

  @Test
  fun a_folder_shows_its_own_notes_without_naming_itself() {
    val rows = NotesViewModel.rows(ui, Place.Folder(1), null)
    assertEquals(listOf(2L), rows.map { it.id })
    assertEquals("Dec 8  ·  Intro to the class", rows[0].line)
  }

  @Test
  fun a_search_in_a_folder_looks_in_the_folders_inside_it() {
    assertEquals(listOf(3L, 2L), NotesViewModel.rows(ui, Place.Folder(1), setOf(3L, 2L, 4L)).map { it.id })
    assertEquals(listOf(4L), NotesViewModel.rows(ui, Place.All, setOf(4L)).map { it.id })
  }

  @Test
  fun labels_and_titles_follow_the_pc() {
    assertEquals("Unfiled  ·  1", ui.label("Unfiled", 1))
    assertEquals("Home", ui.label("Home", 0))
    assertEquals("All notes", ui.title(Place.All))
    assertEquals("Biology", ui.title(Place.Folder(2)))
  }

  @Test
  fun the_folder_tree_puts_each_folder_under_its_parent() {
    val tree = NotesRepository.tree(folders + folder(5, "Lost", parent = 77))
    assertEquals(listOf("School" to 0, "Biology" to 1, "Home" to 0, "Lost" to 0), tree.map { it.folder.name to it.depth })
    assertEquals(setOf(1L, 2L), NotesRepository.inside(folders, 1))
  }

  @Test
  fun a_list_summary_counts_what_is_left() {
    assertEquals("Packing  ·  2 left", ListSummary("Packing", 3, 2).label)
    assertEquals("Shopping", ListSummary("Shopping", 0, 0).label)
  }
}
