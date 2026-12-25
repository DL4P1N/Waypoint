package io.github.dl4p1n.waypoint.spots

import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.session.SavedSpotEntity
import io.github.dl4p1n.waypoint.notes.NoteRows
import kotlinx.datetime.LocalDateTime

/** A saved spot from Save my spot, as Notes lists it on both phones: the project, and "Dec 8  ·  stopped at". */
data class SavedSpotRow(val id: Long, val project: String, val line: String) {
  companion object {
    /** The page's name, and its row's on Notes. */
    const val TITLE = "Saved spots"
    const val SUBTITLE = "From Save my spot"
    const val NEWEST_FIRST = "Newest first"
    const val EMPTY = "No saved spots yet. Save my spot keeps one."

    /** "Dec 8  ·  page 2", or just "Dec 8" when where it stopped wasn't written down, as the PC's Notes column. */
    fun line(savedAt: LocalDateTime?, stopped: String?): String = listOfNotNull(savedAt?.let(NoteRows::day), stopped?.ifEmpty { null }).joinToString("  ·  ")

    fun of(spot: SavedSpotEntity) = SavedSpotRow(spot.id, spot.project, line(StoredForms.readMoment(spot.createdAt), spot.stopped))
  }
}
