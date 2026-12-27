package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.core.notes.NoteListing
import io.github.dl4p1n.waypoint.data.NoteRowData
import io.github.dl4p1n.waypoint.data.StoredForms
import kotlinx.datetime.LocalDateTime

/** Where a list of notes is: All, Unfiled, or one folder. */
sealed interface Place {
  data object All : Place

  data object Unfiled : Place

  data class Folder(val id: Long) : Place
}

/** Everything the Notes pages show: the folders as a tree, how many notes each holds, and the notes. */
data class NotesState(
  val folders: List<ShownFolder> = emptyList(),
  /** Notes right in each folder, not counting the folders inside it. The null key is Unfiled. */
  val counts: Map<Long?, Int> = emptyMap(),
  val rows: List<NoteRowData> = emptyList(),
  val loaded: Boolean = false,
) {
  fun folder(id: Long): ShownFolder? = folders.firstOrNull { it.folder.id == id }

  /** A place's name as a list's title shows it, as on the PC. */
  fun title(place: Place): String =
    when (place) {
      Place.All -> NoteWords.ALL_NOTES
      Place.Unfiled -> NoteWords.UNFILED
      is Place.Folder -> folder(place.id)?.folder?.name ?: NoteWords.NOTES
    }

  /** "Unfiled  ·  1", or a folder's name and its count, as the PC's column labels them. */
  fun label(name: String, count: Int): String = if (count > 0) "$name  ·  $count" else name
}

/** A note as its row shows it: the title, and "Dec 8  ·  Folder  ·  first line". */
data class NoteRow(val id: Long, val title: String, val line: String, val folderId: Long?)

/** A place a note or folder can move to, as a picker lists it: null is Unfiled (or the top level), [depth] indents it. */
data class PlaceChoice(val folderId: Long?, val name: String, val depth: Int)

/** What the Notes pages list, worked out from the rows: the Android app's NotesViewModel.rows and its pickers. */
object NoteRows {
  private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

  /** "Dec 8", as Android's "MMM d" in US English. */
  fun day(moment: LocalDateTime): String = "${months[moment.month.ordinal]} ${moment.day}"

  /** The state from the rows and folders: notes in a folder that's gone count as Unfiled. */
  fun state(rows: List<NoteRowData>, folders: List<ShownFolder>): NotesState {
    val known = folders.map { it.folder.id }.toSet()
    val counts = rows.groupingBy { row -> row.folderId?.takeIf { it in known } }.eachCount()
    return NotesState(folders, counts, rows, loaded = true)
  }

  /** The notes in a place, newest first, each with the line the PC shows under its title. */
  fun rows(ui: NotesState, place: Place, matches: Set<Long>?): List<NoteRow> {
    val known = ui.folders.associate { it.folder.id to it.folder.name }
    return here(ui, place, matches, known.keys).map { row(it, place, known) }.toList()
  }

  /** The newest note in a place as its row, or null. Only that one note's line is worked out, where [rows] reads them all. */
  fun newest(ui: NotesState, place: Place): NoteRow? {
    val known = ui.folders.associate { it.folder.id to it.folder.name }
    return here(ui, place, null, known.keys).firstOrNull()?.let { row(it, place, known) }
  }

  /** How many notes a place holds, without working out any of their lines. */
  fun count(ui: NotesState, place: Place): Int = here(ui, place, null, ui.folders.map { it.folder.id }.toSet()).count()

  private fun here(ui: NotesState, place: Place, matches: Set<Long>?, known: Set<Long>): Sequence<NoteRowData> {
    val searching = matches != null
    val inside =
      if (place is Place.Folder) {
        // A search in a folder looks in the folders inside it too.
        if (searching) NoteStore.inside(ui.folders.map { it.folder }, place.id) else setOf(place.id)
      } else {
        emptySet()
      }
    return ui.rows.asSequence().filter { row ->
      val folder = row.folderId?.takeIf { it in known }
      val here =
        when (place) {
          Place.All -> true
          Place.Unfiled -> folder == null
          is Place.Folder -> folder != null && folder in inside
        }
      here && (matches == null || row.id in matches)
    }
  }

  private fun row(row: NoteRowData, place: Place, known: Map<Long, String>): NoteRow {
    val folder = row.folderId?.takeIf { it in known && !(place is Place.Folder && it == place.id) }?.let { known[it] }
    val date = runCatching { StoredForms.readMoment(row.createdAt) }.getOrNull()?.let(::day) ?: ""
    val start = if (folder == null) date else "$date  ·  $folder"
    val first = NoteListing.preview(row.title, row.head)
    return NoteRow(row.id, row.title, if (first.isEmpty()) start else "$start  ·  $first", row.folderId)
  }

  /** Where a note in [from] can move: Unfiled unless it's there, then every other folder. */
  fun noteDestinations(ui: NotesState, from: Long?): List<PlaceChoice> = buildList {
    if (from != null) add(PlaceChoice(null, NoteWords.UNFILED, 0))
    ui.folders.filter { it.folder.id != from }.forEach { add(PlaceChoice(it.folder.id, it.folder.name, it.depth)) }
  }

  /** Where a folder can move: the top level unless it's there, then every folder but itself, those inside it and its parent. */
  fun folderDestinations(ui: NotesState, folderId: Long): List<PlaceChoice> {
    val folder = ui.folder(folderId)?.folder ?: return emptyList()
    val inside = NoteStore.inside(ui.folders.map { it.folder }, folder.id)
    return buildList {
      if (folder.parentId != null) add(PlaceChoice(null, NoteWords.TOP_LEVEL, 0))
      ui.folders.filter { it.folder.id !in inside && it.folder.id != folder.parentId }.forEach { add(PlaceChoice(it.folder.id, it.folder.name, it.depth)) }
    }
  }

  /** The note's folder, if it's still there: a note in a folder that's gone is Unfiled. */
  fun knownFolder(ui: NotesState, folderId: Long?): Long? = folderId?.takeIf { id -> ui.folders.any { it.folder.id == id } }
}

/** The Notes pages' words, the Android app's and the PC's. */
object NoteWords {
  const val NOTES = "Notes"
  const val ALL = "All"
  const val ALL_NOTES = "All notes"
  const val UNFILED = "Unfiled"
  const val TOP_LEVEL = "Top level"
  const val SEARCH_HINT = "Search notes"
  const val TITLE_HINT = "Title"
  const val SAVED = "Saved"
  const val UNDO = "Undo"
  const val NO_MATCHES = "No notes match that search."
  const val EMPTY_FOLDER = "No notes in this folder yet. Add one with +."
  const val EMPTY_PLACE = "No notes here."
  const val CANT_MOVE_FOLDER = "That folder can't go there."
  const val SHOW_MARKDOWN = "Show Markdown"
  const val SHOW_FORMATTED = "Show formatted"
  const val NOTE_GONE = "This note was deleted. What you type here is kept as a new note."

  fun moved(title: String, folder: String) = "Moved $title to $folder"

  fun deleted(title: String) = "Deleted $title"

  fun deletedFolder(name: String, notes: Int) = if (notes == 0) "Deleted the folder $name" else "Deleted the folder $name. Its notes were kept."

  fun folderNotDeleted(name: String) = "$name has notes in it now, so it wasn't deleted."

  fun deleteFolderQuestion(name: String, notes: Int) =
    if (notes == 1) "Delete $name? It has 1 note. Where should it go?" else "Delete $name? It has $notes notes. Where should they go?"

  const val DELETE_FOLDER_NOTE = "Notes are never deleted with a folder. Folders inside it move up a level."

  fun moveTo(where: String, notes: Int) = if (notes == 1) "Move it to $where" else "Move them to $where"
}
