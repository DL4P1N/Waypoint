package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesDemo
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoDemo
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The phone's local time now, in whatever zone it's in. */
@OptIn(ExperimentalTime::class)
fun localNow(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

/**
 * What a test launch asks for, from its launch arguments (CI's screenshots; see .github/workflows/ios.yml). An
 * ordinary launch from the home screen has none of these, so it opens the saved database as it is.
 * - `-waypointDemo`: start from an empty database with a few made-up items (TodoDemo) and notes (NotesDemo).
 * - `-waypointAdd <text>`: add a line as the capture box would, after any demo items.
 * - `-waypointPages`: open with the page list showing.
 * - `-waypointPage <page>`: open on a page, by its name or label (`Notes`).
 * - `-waypointNotes <place>`: on Notes, open a list of notes: `All`, `Unfiled`, or a folder's name.
 * - `-waypointNote <title>`: on Notes, open the note with that title to edit.
 */
data class LaunchOptions(
  val demo: Boolean = false,
  val add: String? = null,
  val pages: Boolean = false,
  val page: String? = null,
  val notesPlace: String? = null,
  val note: String? = null,
) {
  /** The page to open on, To do unless [page] names another. */
  val startPage: Page
    get() = page?.let { name -> Page.entries.firstOrNull { it.name.equals(name, ignoreCase = true) || it.label.equals(name, ignoreCase = true) } } ?: Page.Todo

  companion object {
    const val DEMO = "-waypointDemo"
    const val ADD = "-waypointAdd"
    const val PAGES = "-waypointPages"
    const val PAGE = "-waypointPage"
    const val NOTES_PLACE = "-waypointNotes"
    const val NOTE = "-waypointNote"

    private fun List<String>.valueOf(name: String): String? = indexOf(name).takeIf { it >= 0 }?.let { getOrNull(it + 1) }?.takeIf { it.isNotBlank() }

    fun read(arguments: List<String>): LaunchOptions =
      LaunchOptions(
        demo = DEMO in arguments,
        add = arguments.valueOf(ADD),
        pages = PAGES in arguments,
        page = arguments.valueOf(PAGE),
        notesPlace = arguments.valueOf(NOTES_PLACE),
        note = arguments.valueOf(NOTE),
      )
  }
}

/** Puts in the demo items and adds the line a test launch asked for, in that order. */
suspend fun LaunchOptions.applyTo(store: TodoStore, model: TodoModel) {
  if (demo) TodoDemo.items(localNow().date).forEach { store.insert(it) }
  add?.let(model::add)
}

/** Puts in the demo notes, then opens the list and the note a test launch asked for. */
suspend fun LaunchOptions.applyTo(store: NoteStore, model: NotesModel) {
  if (demo) store.insertDemo(NotesDemo.demo(localNow().date))
  notesPlace?.let { model.openPlaceNamed(it) }
  note?.let { model.openNoteTitled(it) }
}
