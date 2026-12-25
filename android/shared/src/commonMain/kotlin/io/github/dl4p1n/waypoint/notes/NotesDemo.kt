package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.session.SavedSpotEntity
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus

/**
 * A few made-up folders and notes for a test launch's screenshots (the iPhone's -waypointNotesDemo launch argument): a
 * folder with one inside it, notes in each and one Unfiled, written with headings, lists, a checklist, a quote, a link
 * and code, so the list and the editor show their parts. Nothing here is anyone's real data.
 */
object NotesDemo {
  data class Folder(val name: String, val parent: String? = null, val createdAt: String)

  data class Note(val title: String, val body: String, val folder: String?, val createdAt: String)

  data class Demo(val folders: List<Folder>, val notes: List<Note>)

  /** The title of the note a test launch opens to show the editor. */
  const val OPEN_TITLE = "Camping trip"

  /** Made-up saved spots for the Saved spots page, from days before [today], so tonight's list has its own to tick. */
  fun spots(today: LocalDate): List<SavedSpotEntity> =
    listOf(Triple("Made-up essay", "page 2", 3), Triple("Lab report", null, 2)).map { (project, stopped, daysAgo) ->
      val at = LocalDateTime(today.minus(daysAgo, DateTimeUnit.DAY), LocalTime(16, 0))
      SavedSpotEntity(project = project, stopped = stopped, next = null, links = "[]", thoughts = "[]", createdAt = StoredForms.storeMoment(at)!!)
    }

  fun demo(today: LocalDate): Demo {
    fun at(daysAgo: Int, hour: Int) = StoredForms.storeMoment(LocalDateTime(today.minus(daysAgo, DateTimeUnit.DAY), LocalTime(hour, 0)))!!
    return Demo(
      folders =
        listOf(
          Folder("School", createdAt = at(30, 9)),
          Folder("Biology", parent = "School", createdAt = at(30, 9)),
          Folder("Home", createdAt = at(30, 9)),
        ),
      notes =
        listOf(
          Note(
            "Cell structure",
            "# Cell structure\n\nThe **mitochondria** make energy for the cell.\n\n1. Nucleus\n2. Ribosomes\n3. Cell membrane\n",
            "Biology",
            at(9, 10),
          ),
          Note("Study plan", "Week 1: read chapters *one* and *two*.\n\n> Ask about the lab on Friday.\n", "School", at(6, 16)),
          Note("Paint colours", "Kitchen: `soft white`, two coats.\n\nSee [the paint shop](https://example.com/paint) for samples.\n", "Home", at(3, 12)),
          Note(
            OPEN_TITLE,
            """
            |## Packing
            |
            |- [x] Tent and stakes
            |- [x] Sleeping bags
            |- [ ] Water, two bottles each
            |- [ ] Trail mix
            |
            |## Plan
            |
            |- Leave **Saturday** at 8
            |  - Stop for ice on the way
            |- Hike the *lake loop* on Sunday
            |
            |> Check the weather the night before.
            |
            |---
            |
            |Campsite number: `B-12`
            |""".trimMargin(),
            null,
            at(1, 19),
          ),
          Note("", "Gift ideas for the book club swap\n\nA cookbook, or the puzzle with the lighthouse.\n", null, at(0, 8)),
        ),
    )
  }
}
