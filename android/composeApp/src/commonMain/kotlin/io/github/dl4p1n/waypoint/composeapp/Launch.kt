package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.lists.ListsDemo
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesDemo
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoDemo
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** The phone's local time now, in whatever zone it's in. */
@OptIn(ExperimentalTime::class)
fun localNow(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

/**
 * What a test launch asks for, from its launch arguments (CI's screenshots; see .github/workflows/ios.yml). An
 * ordinary launch from the home screen has none of these, so it opens the saved database as it is.
 * - `-waypointDemo`: start from an empty database with a few made-up items (TodoDemo).
 * - `-waypointAdd <text>`: add a line as the capture box would, after any demo items.
 * - `-waypointMore`: open with More's sheet up over the page. `-waypointPages`, the old page list's, does the same.
 * - `-waypointListsDemo`: put in a few made-up lists (ListsDemo), into whatever database is there.
 * - `-waypointPage <page>`: open on that page, by its name or label (`Home`, `Todo` or "To do", `Week`, `Budget`,
 *   `WaitingOn`, `Bedtime`, `Lists`, `Notes`, `History`, `Find`, `Settings`). Without it the app opens on Home.
 * - `-waypointList <name>`: on Lists, open the list with that name.
 * - `-waypointNotesDemo`: put in a few made-up folders and notes (NotesDemo), into whatever database is there.
 * - `-waypointNotes <place>`: on Notes, open a list of notes: `All`, `Unfiled`, or a folder's name.
 * - `-waypointNote <title>`: on Notes, open the note with that title to edit.
 * - `-waypointBedtimeDemo`: put in made-up work hours and bedtime choices (BedtimeDemo) that put now in tonight's
 *   wind-down when the clock allows, into whatever database is there.
 * - `-waypointNotificationsReport`: after each time the notifications are set, write what was planned and set to
 *   `notifications.txt` in the app's Documents folder (and the log), for CI to read.
 */
data class LaunchOptions(
  val demo: Boolean = false,
  val add: String? = null,
  val more: Boolean = false,
  val listsDemo: Boolean = false,
  val page: String? = null,
  val list: String? = null,
  val notesDemo: Boolean = false,
  val notesPlace: String? = null,
  val note: String? = null,
  val bedtimeDemo: Boolean = false,
  val notificationsReport: Boolean = false,
) {
  /** The page to open on: the one asked for, or Home. */
  val startPage: Page get() = page?.let(Page::named) ?: Page.Home

  companion object {
    const val DEMO = "-waypointDemo"
    const val ADD = "-waypointAdd"
    const val MORE = "-waypointMore"
    const val PAGES = "-waypointPages"
    const val LISTS_DEMO = "-waypointListsDemo"
    const val PAGE = "-waypointPage"
    const val LIST = "-waypointList"
    const val NOTES_DEMO = "-waypointNotesDemo"
    const val NOTES_PLACE = "-waypointNotes"
    const val NOTE = "-waypointNote"
    const val BEDTIME_DEMO = "-waypointBedtimeDemo"
    const val NOTIFICATIONS_REPORT = "-waypointNotificationsReport"

    fun read(arguments: List<String>): LaunchOptions =
      LaunchOptions(
        demo = DEMO in arguments,
        add = arguments.valueOf(ADD),
        more = MORE in arguments || PAGES in arguments,
        listsDemo = LISTS_DEMO in arguments,
        page = arguments.valueOf(PAGE),
        list = arguments.valueOf(LIST),
        notesDemo = NOTES_DEMO in arguments,
        notesPlace = arguments.valueOf(NOTES_PLACE),
        note = arguments.valueOf(NOTE),
        bedtimeDemo = BEDTIME_DEMO in arguments,
        notificationsReport = NOTIFICATIONS_REPORT in arguments,
      )

    /** The argument after [name], when there is one and it isn't blank. */
    private fun List<String>.valueOf(name: String): String? = indexOf(name).takeIf { it >= 0 }?.let { getOrNull(it + 1) }?.takeIf { it.isNotBlank() }
  }
}

/** Puts in the made-up lists a test launch asked for. */
suspend fun LaunchOptions.applyTo(lists: ListsStore) {
  if (listsDemo) ListsDemo.putIn(lists)
}

/** Puts in the demo items and adds the line a test launch asked for, in that order. */
suspend fun LaunchOptions.applyTo(store: TodoStore, model: TodoModel) {
  if (demo) TodoDemo.items(localNow().date).forEach { store.insert(it) }
  add?.let(model::add)
}

/** Puts in the made-up notes a test launch asked for, then opens the list and the note it named. */
suspend fun LaunchOptions.applyTo(store: NoteStore, model: NotesModel) {
  if (notesDemo) store.insertDemo(NotesDemo.demo(localNow().date))
  notesPlace?.let { model.openPlaceNamed(it) }
  note?.let { model.openNoteTitled(it) }
}

/** Puts in the made-up work hours and bedtime choices a test launch asked for. */
suspend fun LaunchOptions.applyTo(evening: EveningStore) {
  if (bedtimeDemo) BedtimeDemo.putIn(evening, localNow())
}

/**
 * Made-up work hours and bedtime choices for a test launch's Bedtime screenshots: shifts from home every morning, two
 * named wind-down steps and one extra routine step, and a latest bedtime half an hour from [now], so the wind-down (an
 * hour and a half before bed) is on and tonight's list shows. In the morning that only works until 7 AM, with a short
 * night before a late-morning shift; after that the page shows tomorrow night's plan instead.
 */
object BedtimeDemo {
  @OptIn(ExperimentalTime::class)
  suspend fun putIn(evening: EveningStore, now: LocalDateTime) {
    val bed = now.toInstant(TimeZone.UTC).plus(30.minutes).toLocalDateTime(TimeZone.UTC).time
    val afternoon = bed.hour >= 12
    evening.setWorkFromHome(true)
    evening.setWeekly(Work.WEEK, if (afternoon) LocalTime(11, 30) else LocalTime(11, 59), if (afternoon) LocalTime(15, 30) else LocalTime(15, 59))
    evening.setChoices(
      BedtimeChoices(
        sleepHours = if (afternoon) 8.0 else 5.0,
        readyMinutes = if (afternoon) 45 else 0,
        latestBedtime = BedtimeChoices.formatTime(LocalTime(bed.hour, bed.minute)),
        eveningStep = true,
        windDownStep = true,
        routineSteps = listOf("Lay out tomorrow's clothes"),
        eveningStepName = "Stretch",
        windDownStepName = "Read a little",
      )
    )
  }
}
