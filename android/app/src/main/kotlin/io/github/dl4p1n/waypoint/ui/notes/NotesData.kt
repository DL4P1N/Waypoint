package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.session.SavedSpotDao
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.Serializable

/** A message for the Notes pages' Undo bar, with what Undo does, if anything. */
class NoteMessage(val text: String, val undo: (suspend () -> Unit)? = null)

/**
 * Messages from one Notes screen to the next, such as "Deleted Hike ideas" said by the list after the editor closes.
 * A message waits until a Notes page is showing to take it.
 */
class NotesBus {
  private val channel = Channel<NoteMessage>(Channel.BUFFERED)
  val messages: Flow<NoteMessage> = channel.receiveAsFlow()

  fun say(message: NoteMessage) {
    channel.trySend(message)
  }
}

/** The notes repository and message bus the Notes pages share, made once for the app. */
object NotesData {
  @Volatile private var repository: NotesRepository? = null
  val bus = NotesBus()

  /** The lists shown under "Lists": the Lists page's own, Shopping first. */
  fun lists(app: WaypointApp): ListSummaries = ListSummaries.from(app.lists)

  /** The spots kept by Save my spot, newest first. */
  fun savedSpots(app: WaypointApp): SavedSpots = SavedSpots.from(app.database.savedSpots())

  fun repository(app: WaypointApp): NotesRepository =
    repository ?: synchronized(this) { repository ?: NotesRepository(app.database, Now { LocalDateTime.now() }).also { repository = it } }
}

/**
 * A list as the Notes page shows it under "Lists", as on the PC: "Packing  ·  2 left". With no lists the heading
 * stays hidden.
 */
data class ListSummary(val name: String, val entries: Int, val left: Int) {
  /** "Packing  ·  2 left", or just the name for a list with nothing in it, as the PC's column writes it. */
  val label: String
    get() = if (entries == 0) name else "$name  ·  $left left"
}

/** Where the Notes page reads the lists from. */
fun interface ListSummaries {
  fun observe(): Flow<List<ListSummary>>

  companion object {
    val None = ListSummaries { flowOf(emptyList()) }

    /** The Lists page's lists, Shopping first, each with how much is left. */
    fun from(lists: ListsRepository) =
      ListSummaries { lists.observeSummaries().map { all -> all.map { ListSummary(it.name, entries = it.total, left = it.openCount) } } }
  }
}

/** A saved spot from Save my spot, as the Notes page lists it: the project, and "Dec 8  ·  stopped at". */
data class SavedSpotRow(val id: Long, val project: String, val line: String) {
  companion object {
    private val day = DateTimeFormatter.ofPattern("MMM d", Locale.US)

    /** "Dec 8  ·  page 2", or just "Dec 8" when where it stopped wasn't written down, as the PC's Notes column. */
    fun line(savedAt: LocalDateTime, stopped: String?): String {
      val date = savedAt.format(day)
      return if (stopped.isNullOrEmpty()) date else "$date  ·  $stopped"
    }
  }
}

/** Where the Saved spots page reads the spots from. */
fun interface SavedSpots {
  fun observe(): Flow<List<SavedSpotRow>>

  companion object {
    val None = SavedSpots { flowOf(emptyList()) }

    /** The spots Save my spot kept (the handoffs table), newest first. */
    fun from(dao: SavedSpotDao) =
      SavedSpots { dao.observeAll().map { rows -> rows.map { SavedSpotRow(it.id, it.project, SavedSpotRow.line(Formats.readMoment(it.createdAt)!!, it.stopped)) } } }
  }
}

/** Where a list of notes is: All, Unfiled, or one folder. Kept as text so it can be a navigation key. */
@Serializable
sealed interface Place {
  @Serializable data object All : Place

  @Serializable data object Unfiled : Place

  @Serializable data class Folder(val id: Long) : Place
}
