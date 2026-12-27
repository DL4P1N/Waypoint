package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.composeapp.find.FindModel
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.extras.WaitingOnEntity
import io.github.dl4p1n.waypoint.lists.ListsDemo
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesDemo
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoDemo
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlinx.coroutines.flow.first
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.DayOfWeek
import io.github.dl4p1n.waypoint.week.WeekDemo
import io.github.dl4p1n.waypoint.calendar.LeaveDemo
import io.github.dl4p1n.waypoint.budget.BudgetDemo
import io.github.dl4p1n.waypoint.budget.BudgetStore
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlinx.datetime.LocalDateTime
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
 * - `-waypointDoseDemo`: put in a made-up daily dose at 8 PM, into whatever database is there, so To do has its Took it
 *   and its notifications (today's and the next week's) are planned.
 * - `-waypointEdit <title>`: open the Edit form for the To do item with that title, after any demo items.
 * - `-waypointStart <title>`: Start now on the open To do item with that title, after any demo items.
 * - `-waypointMore`: open with More's sheet up over the page. `-waypointPages`, the old page list's, does the same.
 * - `-waypointListsDemo`: put in a few made-up lists (ListsDemo), into whatever database is there.
 * - `-waypointPage <page>`: open on that page, by its name or label (`Home`, `Todo` or "To do", `Week`, `Budget`,
 *   `WaitingOn`, `Bedtime`, `Lists`, `Notes`, `History`, `Find`, `Settings`). Without it the app opens on Home.
 * - `-waypointList <name>`: on Lists, open the list with that name.
 * - `-waypointNotesDemo`: put in a few made-up folders, notes and saved spots (NotesDemo), into whatever database is there.
 * - `-waypointNotes <place>`: on Notes, open a list of notes: `All`, `Unfiled`, `Saved spots`, or a folder's name.
 * - `-waypointNote <title>`: on Notes, open the note with that title to edit.
 * - `-waypointBedtimeDemo`: put in made-up work hours and bedtime choices (BedtimeDemo) that put now in tonight's
 *   wind-down when the clock allows, into whatever database is there.
 * - `-waypointNotificationsReport`: after each time the notifications are set, write what was planned and set to
 *   `notifications.txt` in the app's Documents folder (and the log), for CI to read.
 * - `-waypointMoreDemo`: put in a few made-up items for Waiting on and History (two waits, one due today, and three
 *   things finished today), into whatever database is there.
 * - `-waypointFind <words>`: on Find, type these words into the box.
 * - `-waypointWeekDemo`: put in a made-up calendar, regular schedule and Personal filter for this week (WeekDemo),
 *   into whatever database is there, so Week has classes, a shift, markers and free time to show.
 * - `-waypointPair`: open Settings' Pair with your PC (on Settings, unless `-waypointPage` asks for another page).
 * - `-waypointWorkDemo`: put in made-up work hours, a shift and an hourly rate for Settings' Work hours.
 * - `-waypointLeaveDemo`: put a made-up class with 20 minutes to get there on the regular schedule, starting a little
 *   over an hour from now (LeaveDemo), so Home shows its "leave by" and both Time to leave notifications are set.
 * - `-waypointBudgetDemo`: put in a made-up budget (BudgetDemo: categories, accounts at made-up banks, purchases, a
 *   pay schedule, a bill, a goal, a waiting purchase, and one payment app payment that asks what it was, so Budget
 *   shows safe to spend and the bar its dot), into whatever database is there.
 * - `-waypointNoSync`: no PC sync at all while the app runs (no sync on launch, on coming back or after changes, and
 *   none in the background refresh), for a launch that checks whether sync is what goes wrong.
 * - `-waypointBackground <name>`: show this background (`black`, `graphite`, `midnight`, `light`, `sepia`) for this
 *   run, without saving it, as if picked in Settings, Look.
 * - `-waypointCalendarLink <address>`: add this calendar link as if it were pasted into Settings, Calendar links
 *   (which turns Read calendar links on and reads it once), into whatever database is there. The address is never
 *   written to the log or the startup file.
 * - `-waypointStartupFile`: write each startup step to `startup.txt` in the app's Documents folder (StartupSteps), for CI
 *   to print when the app stops. Without it release launches write no file; the steps still go to the log.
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
  val moreDemo: Boolean = false,
  val find: String? = null,
  val weekDemo: Boolean = false,
  val pair: Boolean = false,
  val workDemo: Boolean = false,
  val leaveDemo: Boolean = false,
  val budgetDemo: Boolean = false,
  val noSync: Boolean = false,
  val startupFile: Boolean = false,
  val background: String? = null,
  val doseDemo: Boolean = false,
  val edit: String? = null,
  val calendarLink: SecretText? = null,
  val start: String? = null,
) {
  /** The page to open on: the one asked for, Settings for pairing, or Home. */
  val startPage: Page get() = page?.let(Page::named) ?: if (pair) Page.Settings else Page.Home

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
    const val MORE_DEMO = "-waypointMoreDemo"
    const val FIND = "-waypointFind"
    const val WEEK_DEMO = "-waypointWeekDemo"
    const val PAIR = "-waypointPair"
    const val WORK_DEMO = "-waypointWorkDemo"
    const val LEAVE_DEMO = "-waypointLeaveDemo"
    const val BUDGET_DEMO = "-waypointBudgetDemo"
    const val NO_SYNC = "-waypointNoSync"
    const val STARTUP_FILE = "-waypointStartupFile"
    const val BACKGROUND = "-waypointBackground"
    const val DOSE_DEMO = "-waypointDoseDemo"
    const val EDIT = "-waypointEdit"
    const val CALENDAR_LINK = "-waypointCalendarLink"
    const val START = "-waypointStart"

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
        moreDemo = MORE_DEMO in arguments,
        find = arguments.valueOf(FIND),
        weekDemo = WEEK_DEMO in arguments,
        pair = PAIR in arguments,
        workDemo = WORK_DEMO in arguments,
        leaveDemo = LEAVE_DEMO in arguments,
        budgetDemo = BUDGET_DEMO in arguments,
        noSync = NO_SYNC in arguments,
        startupFile = STARTUP_FILE in arguments,
        background = arguments.valueOf(BACKGROUND),
        doseDemo = DOSE_DEMO in arguments,
        edit = arguments.valueOf(EDIT),
        calendarLink = arguments.valueOf(CALENDAR_LINK)?.let(::SecretText),
        start = arguments.valueOf(START),
      )

    /** The argument after [name], when there is one and it isn't blank. */
    private fun List<String>.valueOf(name: String): String? = indexOf(name).takeIf { it >= 0 }?.let { getOrNull(it + 1) }?.takeIf { it.isNotBlank() }
  }
}

/** Text that mustn't be written down, such as a calendar link: printing it, or the options it's in, shows only that it was given. */
class SecretText(val value: String) {
  override fun toString(): String = "(given)"
}

/** Puts in the made-up lists a test launch asked for. */
suspend fun LaunchOptions.applyTo(lists: ListsStore) {
  if (listsDemo) ListsDemo.putIn(lists)
}

/** Puts in the demo items, adds the line and opens the Edit form a test launch asked for, in that order. */
suspend fun LaunchOptions.applyTo(store: TodoStore, model: TodoModel) {
  if (demo) TodoDemo.items(localNow().date).forEach { store.insert(it) }
  if (doseDemo) store.add(TodoDemo.dose(localNow().date))
  add?.let(model::add)
  edit?.let { title -> store.observe().first().firstOrNull { it.title == title }?.let { model.openEdit(it.id) } }
}

/** Puts in the made-up notes a test launch asked for, then opens the list and the note it named. */
suspend fun LaunchOptions.applyTo(db: WaypointDatabase, store: NoteStore, model: NotesModel) {
  if (notesDemo) {
    store.insertDemo(NotesDemo.demo(localNow().date))
    NotesDemo.spots(localNow().date).forEach { db.savedSpots().insert(it) }
  }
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

/**
 * Puts in the made-up waits and History a test launch asked for: one wait whose follow-up day is today (so it shows
 * under To follow up, with its red bar), one checking back in a few days, and three things finished today, written
 * through To do's own Done so History has them. Nothing here is anyone's real data.
 */
suspend fun LaunchOptions.applyTo(db: WaypointDatabase, todo: TodoStore, waiting: WaitingStore) {
  if (!moreDemo) return
  val today = localNow().date
  fun task(title: String) = ItemEntity(kind = ItemKind.Task.name, title = title)

  val internship = todo.insert(task("Hear back about the summer internship"))
  db.waiting()
    .insert(
      WaitingOnEntity(
        itemId = internship,
        who = "Ms. Rivera",
        topic = "the summer internship",
        since = StoredForms.storeMoment(today.minus(4, DateTimeUnit.DAY).atTime(LocalTime(9, 30)))!!,
        followUpOn = today.toString(),
        email = "rivera@example.edu",
      )
    )
  val refund = todo.insert(task("Refund for the headphones"))
  waiting.mark(refund, "the help desk", null, null)

  for (title in listOf("Sell the old textbook", "Pay the phone bill", "Print the lab safety form")) {
    todo.finish(todo.insert(task(title)))
  }
}

/** Types the words a test launch asked Find to look for. */
fun LaunchOptions.applyTo(find: FindModel) {
  this.find?.let(find::type)
}

/** Puts in the made-up week a test launch asked for. */
suspend fun LaunchOptions.applyTo(db: WaypointDatabase) {
  if (weekDemo) WeekDemo.putIn(db, localNow().date, TimeZone.currentSystemDefault())
}

/** Puts in the made-up work hours a test launch asked for: mornings three days a week, one evening shift, $18.00 an hour. */
suspend fun LaunchOptions.applyWorkDemo(evening: EveningStore) {
  if (!workDemo) return
  // The Bedtime launch before this one leaves clock-derived hours (11:59 AM) on every day in the shared database;
  // round ones for the other days keep the Settings screenshot the same whatever time it was taken.
  evening.setWeekly(Work.WEEK, LocalTime(11, 0), LocalTime(15, 0))
  evening.setWeekly(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), LocalTime(9, 0), LocalTime(13, 0))
  evening.addShift(localNow().date.plus(2, DateTimeUnit.DAY), LocalTime(17, 0), LocalTime(21, 0))
  evening.setHourlyRate(1_800)
}

/** Puts in the made-up class with a way to get there that a test launch asked for. */
suspend fun LaunchOptions.applyLeaveDemo(db: WaypointDatabase) {
  if (leaveDemo) LeaveDemo.putIn(db, localNow())
}

/** Puts in the made-up budget a test launch asked for. */
suspend fun LaunchOptions.applyTo(budget: BudgetStore) {
  if (budgetDemo) BudgetDemo.putIn(budget)
}
