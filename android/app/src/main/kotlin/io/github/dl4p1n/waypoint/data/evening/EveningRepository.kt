package io.github.dl4p1n.waypoint.data.evening

import android.content.SharedPreferences
import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.core.evening.BedtimeLog
import io.github.dl4p1n.waypoint.core.evening.SummaryLog
import io.github.dl4p1n.waypoint.core.evening.BedtimeSchedule
import io.github.dl4p1n.waypoint.core.evening.BedtimeSettings
import io.github.dl4p1n.waypoint.core.evening.BedtimeTask
import io.github.dl4p1n.waypoint.core.evening.BriefingClass
import io.github.dl4p1n.waypoint.core.evening.EveningReply
import io.github.dl4p1n.waypoint.core.evening.MorningCommitment
import io.github.dl4p1n.waypoint.core.evening.WeeklyHours
import io.github.dl4p1n.waypoint.core.evening.Work
import io.github.dl4p1n.waypoint.core.evening.WorkDate
import io.github.dl4p1n.waypoint.core.evening.WorkShift
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.toItem
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.toJavaInstant
import kotlinx.datetime.toKotlinLocalDate

/**
 * Where bedtime and the briefing learn what's on: the regular schedule and calendar, joined by main's Commitments.
 * The regular schedule is built on another branch; until it's here, the app's source has nothing on it, and bedtime
 * runs from work hours alone. Return null when there's nothing to go on.
 */
fun interface ScheduleSource {
  suspend fun commitments(zone: ZoneId): Commitments?
}

/**
 * Work hours, bedtime and the summaries' data, as the PC keeps them (WaypointDatabase.Bedtime.cs, ManualControls.cs,
 * Pay.cs). Work hours, check-offs and the synced settings are in the database, so they sync; what this phone sent
 * and the summaries' switches are in [local], so they never leave it. The clock and zone are passed in.
 */
class EveningRepository(
  private val db: WaypointDatabase,
  private val clock: Now,
  val local: EveningLocal,
  private val zone: () -> ZoneId = { ZoneId.systemDefault() },
  private val schedule: ScheduleSource = ScheduleSource { null },
) {
  private val dao = db.evening()

  fun now(): LocalDateTime = clock.now()

  fun zone(): ZoneId = zone.invoke()

  // Work hours

  fun observeWeekly(): Flow<List<WeeklyHours>> = dao.observeWeekly().map { rows -> Work.ordered(rows.mapNotNull { it.toWeekly() }) }

  fun observeDates(from: LocalDate): Flow<List<WorkDate>> = dao.observeDatesFrom(from.toString()).map { rows -> rows.mapNotNull { it.toDate() } }

  suspend fun weekly(): List<WeeklyHours> = Work.ordered(dao.weekly().mapNotNull { it.toWeekly() })

  suspend fun dates(): List<WorkDate> = dao.dates().mapNotNull { it.toDate() }

  /** Sets the regular hours for these days, replacing what they had, as SetWeeklyHours. */
  suspend fun setWeekly(days: List<DayOfWeek>, start: LocalTime, end: LocalTime): EveningReply {
    if (days.isEmpty() || start == end) return EveningReply(Work.QUESTION, true)
    val picked = days.distinct()
    db.withTransaction {
      for (day in picked) {
        dao.deleteWeekly(Work.dayName(day))
        dao.insertWeekly(WorkHoursEntity(day = Work.dayName(day), startTime = Formats.storeTime(start)!!, endTime = Formats.storeTime(end)!!))
      }
    }
    return EveningReply(Work.weeklySaved(picked, start, end))
  }

  suspend fun removeWeekly(day: DayOfWeek): EveningReply {
    dao.deleteWeekly(Work.dayName(day))
    return EveningReply(Work.weeklyRemoved(listOf(day)))
  }

  /** Undo of a removed day: only into a day that's still empty, so it never replaces hours set since. */
  suspend fun putWeeklyBack(hours: WeeklyHours): EveningReply =
    if (weekly().any { it.day == hours.day }) EveningReply(Work.weeklyKept(hours.day), true) else setWeekly(listOf(hours.day), hours.start, hours.end)

  /** One shift on one date, which takes the place of that day's usual hours, as AddWorkShift. */
  suspend fun addShift(date: LocalDate, start: LocalTime, end: LocalTime): EveningReply {
    if (start == end) return EveningReply(Work.QUESTION, true)
    setDate(date, start, end)
    return EveningReply(Work.shiftSaved(date, start, end))
  }

  suspend fun setDayOff(date: LocalDate): EveningReply {
    setDate(date, null, null)
    return EveningReply(Work.dayOffSaved(date))
  }

  /** Takes a one-off shift or day off away, so that day goes back to its usual hours. */
  suspend fun removeDate(date: LocalDate): EveningReply =
    if (dao.deleteDate(date.toString()) > 0) EveningReply(Work.dateRemoved(date)) else EveningReply("Nothing was set for that day.", true)

  /** Undo of a removed date: only onto a date that's still back to the usual hours. */
  suspend fun putDatesBack(dates: List<WorkDate>): EveningReply {
    val removed = dates.firstOrNull()?.date ?: return EveningReply("", true)
    if (dao.datesOn(removed.toString()).isNotEmpty()) return EveningReply(Work.dateKept(removed), true)
    var reply = EveningReply("")
    db.withTransaction {
      for (d in dates) {
        dao.insertDate(WorkDateEntity(workDate = d.date.toString(), startTime = Formats.storeTime(d.start), endTime = Formats.storeTime(d.end)))
        reply = if (d.isDayOff) EveningReply(Work.dayOffSaved(d.date)) else EveningReply(Work.shiftSaved(d.date, d.start!!, d.end!!))
      }
    }
    return reply
  }

  /** The old day and the new one change in one write, so a failure between can't drop the day's hours. */
  private suspend fun setDate(date: LocalDate, start: LocalTime?, end: LocalTime?) {
    db.withTransaction {
      dao.deleteDate(date.toString())
      dao.insertDate(WorkDateEntity(workDate = date.toString(), startTime = Formats.storeTime(start), endTime = Formats.storeTime(end)))
    }
  }

  /** The saved commute, else the PC's default of 15 minutes. 0 is working from home. */
  suspend fun commuteMinutes(): Int = Work.readCommute(preference(Work.COMMUTE_KEY)) ?: WorkShift.DEFAULT_COMMUTE_MINUTES

  /** Working from home is a commute of 0, as the PC's check box: the one saved number, two views of it. */
  suspend fun setWorkFromHome(remote: Boolean): EveningReply {
    val minutes = if (remote) 0 else WorkShift.DEFAULT_COMMUTE_MINUTES
    setPreference(Work.COMMUTE_KEY, minutes.toString())
    return EveningReply(Work.commuteSaved(minutes))
  }

  /** Dollars an hour, in cents, else the PC's default. */
  suspend fun hourlyRateCents(): Long = Work.readRate(preference(Work.HOURLY_RATE_KEY)) ?: Work.DEFAULT_RATE_CENTS

  suspend fun setHourlyRate(cents: Long?): EveningReply {
    if (Work.rateProblem(cents)) return EveningReply(Work.RATE_HINT, true)
    setPreference(Work.HOURLY_RATE_KEY, Work.storeRate(cents!!))
    return EveningReply(Work.rateSaved(cents))
  }

  suspend fun shiftsOn(date: LocalDate): List<WorkShift> = Work.shiftsOn(date, weekly(), dates(), commuteMinutes())

  // Bedtime

  suspend fun choices(): BedtimeChoices = BedtimeChoices.parse(preference(BedtimeChoices.KEY))

  /** The settings in use: the saved choices over the PC's defaults (the phone has no settings.json). */
  suspend fun bedtimeSettings(): BedtimeSettings = choices().applyTo(BedtimeSettings())

  /** Returns why they weren't saved, or null once they are. */
  suspend fun setChoices(choices: BedtimeChoices): String? {
    choices.problem()?.let { return it }
    setPreference(BedtimeChoices.KEY, choices.serialize())
    return null
  }

  fun observeChoices(): Flow<BedtimeChoices> =
    dao.observePreferences().map { rows -> BedtimeChoices.parse(rows.firstOrNull { it.uid == PreferenceEntity.uidFor(BedtimeChoices.KEY) }?.value) }

  suspend fun marks(morning: LocalDate): Set<String> = dao.marks(morning.toString()).toSet()

  fun observeMarks(morning: LocalDate): Flow<Set<String>> = dao.observeMarks(morning.toString()).map { it.toSet() }

  suspend fun setMark(morning: LocalDate, step: String, done: Boolean) {
    db.withTransaction {
      if (done) {
        if (step !in dao.marks(morning.toString())) dao.insertMark(BedtimeMarkEntity(morning = morning.toString(), step = step))
        dao.dropMarksBefore(morning.minusDays(NIGHTS_KEPT).toString())
      } else {
        dao.deleteMark(morning.toString(), step)
      }
    }
  }

  /**
   * Tonight's bedtime schedule, from the saved settings, the regular schedule and calendar ([ScheduleSource]) and
   * work hours, all read once, so the schedule's lookups are plain and the same all through one check.
   */
  suspend fun bedtimeSchedule(): BedtimeSchedule {
    val zone = zone()
    val commitments = schedule.commitments(zone)
    val weekly = weekly()
    val dates = dates()
    val commute = commuteMinutes()
    return BedtimeSchedule(
      bedtimeSettings(),
      firstOn = { day -> commitments?.firstOn(day.toKotlinLocalDate(), planNightOnly = true)?.let { MorningCommitment.of(it, zone) } },
      firstShift = { day -> Work.shiftsOn(day, weekly, dates, commute).firstOrNull() },
    )
  }

  /** Today's classes, for the briefing's Class line. */
  suspend fun classesOn(date: LocalDate): List<BriefingClass> {
    val zone = zone()
    return schedule.commitments(zone)?.on(date.toKotlinLocalDate()).orEmpty().filter { it.type == EventType.Class }.map(::briefingClass)
  }

  private fun briefingClass(c: Commitment) = BriefingClass(c.title, c.start.toJavaInstant().atZone(zone()).toLocalTime())

  /** Open items on To do, for the briefing and the Sunday summary. */
  suspend fun openItems(): List<Item> = dao.openItems(TODO_KINDS).map { it.toItem() }

  // Preferences that sync

  suspend fun preference(key: String): String? = dao.preference(PreferenceEntity.uidFor(key))?.value

  fun observePreference(key: String): Flow<String?> =
    dao.observePreferences().map { rows -> rows.firstOrNull { it.uid == PreferenceEntity.uidFor(key) }?.value }

  suspend fun setPreference(key: String, value: String) {
    val uid = PreferenceEntity.uidFor(key)
    db.withTransaction {
      val row = dao.preference(uid)
      if (row == null) dao.insertPreference(PreferenceEntity(value = value, uid = uid)) else if (row.value != value) dao.updatePreference(row.copy(value = value))
    }
  }

  private fun WorkHoursEntity.toWeekly(): WeeklyHours? {
    val d = Work.readDay(day) ?: return null
    return runCatching { WeeklyHours(d, Formats.readTime(startTime)!!, Formats.readTime(endTime)!!) }.getOrNull()
  }

  private fun WorkDateEntity.toDate(): WorkDate? =
    runCatching { WorkDate(LocalDate.parse(workDate), Formats.readTime(startTime), Formats.readTime(endTime)) }.getOrNull()

  companion object {
    /** As the PC keeps 14 nights of check-offs. */
    const val NIGHTS_KEPT = 14L

    /** The kinds that are rows on To do. */
    val TODO_KINDS = listOf("Task", "Deadline", "Reminder", "Event", "Exam")
  }
}

/**
 * What stays on this phone: the bedtime stages it sent and the snooze (the PC's bedtime_sent and bedtime_snooze, which
 * never sync), when each summary last went out, and the summaries' switches. All in SharedPreferences, so none of it
 * is in the database that syncs.
 */
class EveningLocal(private val prefs: SharedPreferences) : BedtimeLog, SummaryLog {
  override var snoozedUntil: LocalDateTime?
    get() = Formats.readMoment(prefs.getString(SNOOZE, null))
    set(value) = prefs.edit().putString(SNOOZE, Formats.storeMoment(value)).apply()

  override fun wasSent(morning: LocalDate, task: BedtimeTask): Boolean = key(morning, task) in sent()

  override fun markSent(morning: LocalDate, task: BedtimeTask) {
    val oldest = morning.minusDays(EveningRepository.NIGHTS_KEPT)
    val kept = sent().filter { runCatching { !LocalDate.parse(it.substringBefore('|')).isBefore(oldest) }.getOrDefault(false) }.toMutableSet()
    kept += key(morning, task)
    prefs.edit().putStringSet(SENT, kept).apply()
  }

  /** Ends tonight's stages, as the PC's Dismiss. The next night starts as usual. */
  fun skipNight(morning: LocalDate) {
    for (task in BedtimeTask.entries) markSent(morning, task)
    snoozedUntil = null
  }

  override var briefingOn: Boolean
    get() = prefs.getBoolean(BRIEFING_ON, true)
    set(value) = prefs.edit().putBoolean(BRIEFING_ON, value).apply()

  override var weekOn: Boolean
    get() = prefs.getBoolean(WEEK_ON, true)
    set(value) = prefs.edit().putBoolean(WEEK_ON, value).apply()

  override var lastBriefing: LocalDate?
    get() = prefs.getString(LAST_BRIEFING, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    set(value) = prefs.edit().putString(LAST_BRIEFING, value?.toString()).apply()

  override var lastWeek: LocalDate?
    get() = prefs.getString(LAST_WEEK, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    set(value) = prefs.edit().putString(LAST_WEEK, value?.toString()).apply()

  private fun sent(): Set<String> = prefs.getStringSet(SENT, emptySet()).orEmpty()

  private fun key(morning: LocalDate, task: BedtimeTask) = "$morning|${task.name}"

  private companion object {
    const val SENT = "bedtime_sent"
    const val SNOOZE = "bedtime_snooze"
    const val BRIEFING_ON = "briefing_on"
    const val WEEK_ON = "week_summary_on"
    const val LAST_BRIEFING = "last_briefing"
    const val LAST_WEEK = "last_weekly_reset"
  }
}
