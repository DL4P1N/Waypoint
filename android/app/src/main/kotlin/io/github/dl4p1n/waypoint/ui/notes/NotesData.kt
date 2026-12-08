package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.NotesRepository
import java.time.LocalDateTime
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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

  /** The lists shown under "Lists". The Lists page sets this; see [ListSummary]. */
  @Volatile var lists: ListSummaries = ListSummaries.None

  /** The spots kept by Save my spot. The reminder cards set this; see [SavedSpotRow]. */
  @Volatile var savedSpots: SavedSpots = SavedSpots.None

  fun repository(app: WaypointApp): NotesRepository =
    repository ?: synchronized(this) { repository ?: NotesRepository(app.database, Now { LocalDateTime.now() }).also { repository = it } }
}

/**
 * LISTS GO HERE. A list as the Notes page shows it under "Lists", as on the PC: "Packing  ·  2 left".
 *
 * The Lists agent exposes a list summary function; wire it into [NotesData.lists] (or pass it to [NotesScreen]) and
 * the rows appear under a "Lists" heading, Shopping first. Until then there are none and the heading stays hidden.
 */
data class ListSummary(val name: String, val entries: Int, val left: Int) {
  /** "Packing  ·  2 left", or just the name for a list with nothing in it, as the PC's column writes it. */
  val label: String
    get() = if (entries == 0) name else "$name  ·  $left left"
}

/** Where the Notes page reads the lists from. Nothing until the Lists page provides it. */
fun interface ListSummaries {
  fun observe(): Flow<List<ListSummary>>

  companion object {
    val None = ListSummaries { flowOf(emptyList()) }
  }
}

/**
 * SAVED SPOTS GO HERE. A saved spot from Save my spot, as the Notes page lists it: the project, and "Dec 8  ·  stopped
 * at". The reminder cards agent is adding a saved_spots table; read it through [SavedSpots] and the list fills in.
 */
data class SavedSpotRow(val id: Long, val project: String, val line: String)

fun interface SavedSpots {
  fun observe(): Flow<List<SavedSpotRow>>

  companion object {
    val None = SavedSpots { flowOf(emptyList()) }
  }
}

/** Where a list of notes is: All, Unfiled, or one folder. Kept as text so it can be a navigation key. */
@Serializable
sealed interface Place {
  @Serializable data object All : Place

  @Serializable data object Unfiled : Place

  @Serializable data class Folder(val id: Long) : Place
}
