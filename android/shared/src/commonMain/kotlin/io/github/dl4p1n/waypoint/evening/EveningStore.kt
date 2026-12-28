package io.github.dl4p1n.waypoint.evening

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.budget.BudgetData
import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.budget.SummaryMoney
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.calendar.toStored
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.evening.BedtimeMarkEntity
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import io.github.dl4p1n.waypoint.data.evening.WorkDateEntity
import io.github.dl4p1n.waypoint.data.evening.WorkHoursEntity
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * What the evening learns from the schedule and calendar: the day's first commitment that plans the night (main's
 * Commitments.firstOn with planNightOnly), the day's classes and when it's busy, read in [zone]. The default has
 * nothing, and bedtime runs from work hours alone.
 */
interface EveningCalendar {
  suspend fun firstMorning(day: LocalDate, zone: TimeZone): MorningCommitment? = null

  /** The day's classes, and what else the regular schedule has that day, for the briefing ([briefingOn]). */
  suspend fun classesOn(day: LocalDate, zone: TimeZone): List<BriefingClass> = emptyList()

  /** When [day] is taken by the schedule and calendar, with the way there and back, for the briefing's study window. */
  suspend fun busyOn(day: LocalDate, zone: TimeZone): List<BusyTime> = emptyList()

  /**
   * [firstMorning] for each of [days], for one build of the bedtime schedule. An implementation that has to read the
   * schedule to answer should read it once here, not once a day; the default asks day by day.
   */
  suspend fun firstMornings(days: List<LocalDate>, zone: TimeZone): Map<LocalDate, MorningCommitment?> = days.associateWith { firstMorning(it, zone) }

  companion object {
    val NONE: EveningCalendar = object : EveningCalendar {}
  }
}

/** The evening's settings page and Tonight card at one moment, for a screen to show as is. */
data class EveningSnapshot(
  /** Settings' line about tonight: "Bed by 11:15 PM for work. Left tonight: brush teeth." */
  val tonightLine: String,
  /** Tonight's checklist, during the wind-down only. */
  val tonight: BedtimeStatus?,
  val choices: BedtimeChoices,
  val settings: BedtimeSettings,
  /** The regular week, Monday first. */
  val weekly: List<WeeklyHours>,
  /** One-off shifts and days off from today on. */
  val dates: List<WorkDate>,
  val commuteMinutes: Int,
  /** Null until a rate is set: paychecks keep their flat amount until then. */
  val hourlyRateCents: Long?,
  val briefingOn: Boolean,
  val weekOn: Boolean,
) {
  /** Working from home: a commute of 0. */
  val workFromHome: Boolean get() = commuteMinutes == 0
}

/**
 * Bedtime, work hours, the morning briefing and the Sunday summary on the shared database, for a phone that uses the
 * shared code (the iPhone so far). It reads and writes exactly what the Android app's EveningRepository and Evening do
 * (the PC's WaypointDatabase.Bedtime.cs, ManualControls.cs and Pay.cs): work hours, check-offs and the synced
 * settings in the database, and what this phone sent in [local]. Bedtime is gentle: notifications only, nothing
 * locked, and every night can be skipped.
 *
 * [clock] is the phone's local time and [zone] its zone. [lastSpotSaved] is when a spot was last saved and [working]
 * the task in progress, both optional. [budget] reads the budget for the summaries' lines about it, only when one is
 * due or planned; without it they leave those lines out.
 */
class EveningStore(
  private val db: WaypointDatabase,
  private val clock: () -> LocalDateTime,
  val local: EveningLocal,
  private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
  private val calendar: EveningCalendar = EveningCalendar.NONE,
  private val lastSpotSaved: suspend () -> LocalDateTime? = { null },
  private val working: suspend () -> String? = { null },
  private val budget: suspend () -> BudgetData? = { null },
) {
  private val dao = db.evening()

  fun now(): LocalDateTime = clock()

  // Work hours

  fun observeWeekly(): Flow<List<WeeklyHours>> = dao.observeWeekly().map { rows -> Work.ordered(rows.mapNotNull { it.toWeekly() }) }

  fun observeDates(from: LocalDate): Flow<List<WorkDate>> = dao.observeDatesFrom(from.toString()).map { rows -> rows.mapNotNull { it.toDate() } }

  suspend fun weekly(): List<WeeklyHours> = Work.ordered(dao.weekly().mapNotNull { it.toWeekly() })

  suspend fun dates(): List<WorkDate> = dao.dates().mapNotNull { it.toDate() }

  /** Sets the regular hours for these days, replacing what they had, as SetWeeklyHours. */
  suspend fun setWeekly(days: List<DayOfWeek>, start: LocalTime, end: LocalTime): EveningReply {
    if (days.isEmpty() || start == end) return EveningReply(Work.QUESTION, true)
    val picked = days.distinct()
    write {
      for (day in picked) {
        dao.deleteWeekly(Work.dayName(day))
        dao.insertWeekly(WorkHoursEntity(day = Work.dayName(day), startTime = StoredForms.storeTime(start)!!, endTime = StoredForms.storeTime(end)!!))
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
    return write {
      var reply = EveningReply("")
      for (d in dates) {
        dao.insertDate(WorkDateEntity(workDate = d.date.toString(), startTime = StoredForms.storeTime(d.start), endTime = StoredForms.storeTime(d.end)))
        reply = if (d.isDayOff) EveningReply(Work.dayOffSaved(d.date)) else EveningReply(Work.shiftSaved(d.date, d.start!!, d.end!!))
      }
      reply
    }
  }

  /** The old day and the new one change in one write, so a failure between can't drop the day's hours. */
  private suspend fun setDate(date: LocalDate, start: LocalTime?, end: LocalTime?) {
    write {
      dao.deleteDate(date.toString())
      dao.insertDate(WorkDateEntity(workDate = date.toString(), startTime = StoredForms.storeTime(start), endTime = StoredForms.storeTime(end)))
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

  /** Dollars an hour, in cents, or null until one is set (no made-up rate, as on the PC). */
  suspend fun hourlyRateCents(): Long? = Work.readRate(preference(Work.HOURLY_RATE_KEY))

  suspend fun setHourlyRate(cents: Long?): EveningReply {
    if (Work.rateProblem(cents)) return EveningReply(Work.RATE_HINT, true)
    setPreference(Work.HOURLY_RATE_KEY, Work.storeRate(cents!!))
    return EveningReply(Work.rateSaved(cents))
  }

  /** The take-home share, days to payday, checking minimum and cushion target in use, for Settings' boxes. */
  fun observeMoneyNumbers(): Flow<MoneyNumbers> =
    dao.observePreferences().map { rows -> MoneyNumbers.read { key -> rows.firstOrNull { it.uid == PreferenceEntity.uidFor(key) }?.value } }

  /** Saves what was typed for one of the money numbers. An emptied box goes back to the usual number. */
  suspend fun setMoneyNumber(which: MoneyNumber, typed: String): EveningReply {
    val number = MoneyNumbers.typed(which, typed)
    val value = number.value ?: return EveningReply(number.text, true)
    // A blank is only written over a number that was set, so clearing an untouched box saves nothing.
    if (value.isNotEmpty() || !preference(which.key).isNullOrEmpty()) setPreference(which.key, value)
    return EveningReply(number.text)
  }

  suspend fun shiftsOn(date: LocalDate): List<WorkShift> = Work.shiftsOn(date, weekly(), dates(), commuteMinutes())

  // Bedtime

  suspend fun choices(): BedtimeChoices = BedtimeChoices.parse(preference(BedtimeChoices.KEY))

  /** The settings in use: the saved choices over the PC's defaults (the phone has no settings.json). */
  suspend fun bedtimeSettings(): BedtimeSettings = choices().applyTo(BedtimeSettings()).copy(reminders = BedtimeSwitch.read(preference(BedtimeSwitch.KEY)))

  /** The Bedtime reminders switch: every bedtime reminder on or off, on the paired devices too. */
  suspend fun setReminders(on: Boolean) = setPreference(BedtimeSwitch.KEY, BedtimeSwitch.write(on))

  fun observeReminders(): Flow<Boolean> = observePreference(BedtimeSwitch.KEY).map(BedtimeSwitch::read)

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
    write {
      if (done) {
        if (step !in dao.marks(morning.toString())) dao.insertMark(BedtimeMarkEntity(morning = morning.toString(), step = step))
        dao.dropMarksBefore(morning.minusDays(EveningLocal.NIGHTS_KEPT).toString())
      } else {
        dao.deleteMark(morning.toString(), step)
      }
    }
  }

  /**
   * The bedtime schedule, from the saved settings, the schedule and calendar ([EveningCalendar]) and work hours, all
   * read once, so the schedule's lookups are plain and the same all through one check. The calendar is read for
   * yesterday through [days] days ahead, which covers tonight, the alarm's next two nights and the planned list.
   */
  suspend fun bedtimeSchedule(days: Int = 3): BedtimeSchedule {
    val zone = zone()
    val today = clock().date
    val firsts = calendar.firstMornings((-1..days.coerceAtLeast(2)).map { offset -> if (offset < 0) today.minusDays(1) else today.plusDays(offset.toLong()) }, zone)
    val weekly = weekly()
    val dates = dates()
    val commute = commuteMinutes()
    return BedtimeSchedule(
      bedtimeSettings(),
      firstOn = { day -> firsts[day] },
      firstShift = { day -> Work.shiftsOn(day, weekly, dates, commute).firstOrNull() },
    )
  }

  /** Today's classes, and what else the regular schedule has, for the briefing's Class and Also on your schedule lines. */
  suspend fun classesOn(date: LocalDate): List<BriefingClass> = calendar.classesOn(date, zone())

  /**
   * Open items on To do as they are on [day], for the briefing and the Sunday summary: the typed ones and the calendar
   * events To do lists that day, in the PC's order ([BriefingItems]).
   */
  suspend fun openItems(day: LocalDate = clock().date): List<ItemEntity> = BriefingItems.open(dao.openItems(TODO_KINDS), calendarEvents(day, day), day, zone())

  /**
   * The calendars' events that a summary from [first] to [last] can list: ones still going on [first], through the
   * farthest day a summary looks ahead (an exam shows from [BriefingItems.EXAM_DAYS] days before).
   */
  private suspend fun calendarEvents(first: LocalDate, last: LocalDate): List<StoredOccurrence> =
    db.calendars().occurrencesBetween(first.toString(), last.plusDays(BriefingItems.EXAM_DAYS + 1L).toString()).map { it.toStored() }

  // The evening's checks and buttons, as the Android app's Evening

  private fun plan(schedule: BedtimeSchedule) = EveningPlan(schedule, local, local)

  /**
   * What's due now, marked as sent: a bedtime stage, the morning briefing, the Sunday summary. The phone shows each as
   * a notification. Call it when the app opens or wakes, before setting [notifications] again.
   */
  suspend fun checkDue(): List<EveningNotice> {
    val now = clock()
    val schedule = bedtimeSchedule()
    val items = openItems(now.date)
    val classes = classesOn(now.date)
    val quiet = schedule.isQuiet(now)
    val briefingDue = local.briefingOn && Summaries.briefingDue(now, local.lastBriefing, quiet)
    val money = if (briefingDue || (local.weekOn && Summaries.weekDue(now, local.lastWeek, quiet))) readBudget() else null
    val study = if (briefingDue) studyLine(now, items, schedule) else null
    return plan(schedule)
      .due(
        now,
        lastSpotSaved(),
        working(),
        briefing = { Briefing.morning(now, items, classes, summaryMoney(money, now, now.date, week = false), study) },
        week = { Briefing.week(now, items, summaryMoney(money, now, now.date, week = true)) },
      )
  }

  /** The budget for the summaries. One that can't be read leaves its lines out rather than the summary. */
  private suspend fun readBudget(): BudgetData? =
    try {
      budget()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }

  /** The budget's figures for a summary that goes out [at], written [today]; null when there are none, or they can't be worked out. */
  private fun summaryMoney(data: BudgetData?, at: LocalDateTime, today: LocalDate, week: Boolean): SummaryMoney? =
    data?.let { runCatching { SummaryMoney.read(it, at, today, zone(), week) }.getOrNull() }

  /** The study window for a briefing that goes out at [at], as the PC's StudyWindows.ForToday. */
  private suspend fun studyLine(at: LocalDateTime, items: List<ItemEntity>, schedule: BedtimeSchedule): String? {
    if (StudyWindows.pickTarget(items, at) == null) return null
    val day = at.date
    // The day before's too, since a night shift ends the next morning.
    val shifts = listOf(day.minusDays(1), day).flatMap { shiftsOn(it) }
    val busy = StudyWindows.busy(day, calendar.busyOn(day, zone()), shifts, items)
    return StudyWindows.line(at, items, busy, StudyWindows.dayEnd(at, schedule))
  }

  /**
   * What's due now, marked as sent and posted to [notices], for a phone that wakes up to check. A bedtime stage goes
   * quietly when [pcShowsStages] says the paired PC is in use and shows its own ([EveningNotices.post]).
   */
  suspend fun checkDue(notices: EveningNotices, pcShowsStages: suspend () -> Boolean = { false }) = EveningNotices.post(checkDue(), notices, pcShowsStages)

  /** When to look again for the evening and the summaries. */
  suspend fun nextAt(): LocalDateTime? = plan(bedtimeSchedule()).nextAt(clock())

  /**
   * The notifications to set ahead for the next [nights] nights, soonest first, for the iPhone's
   * UNUserNotificationCenter: each with its time, title, body and a lasting id. Set the whole list again after any
   * change (work hours, bedtime choices, a check-off, Skip tonight, Not now), and pass a delivered one's id to
   * [delivered].
   */
  suspend fun notifications(nights: Int = 3, limit: Int = EveningNotifications.MAX_PENDING): List<PlannedNotification> {
    val now = clock()
    val zone = zone()
    val schedule = bedtimeSchedule(nights)
    // Each day's summary is written for that day: an appointment two days off isn't on To do yet, but it is tomorrow.
    val typed = dao.openItems(TODO_KINDS)
    val events = calendarEvents(now.date, now.date.plusDays(nights.coerceAtLeast(1).toLong()))
    val itemsOn = HashMap<LocalDate, List<ItemEntity>>()
    fun items(day: LocalDate) = itemsOn.getOrPut(day) { BriefingItems.open(typed, events, day, zone) }
    val classes = HashMap<LocalDate, List<BriefingClass>>()
    val study = HashMap<LocalDate, String?>()
    for (offset in 0 until nights.coerceAtLeast(1)) {
      val day = now.date.plusDays(offset.toLong())
      classes[day] = classesOn(day)
      if (local.briefingOn) study[day] = EveningNotifications.briefingAt(schedule, day)?.takeIf { it > now }?.let { studyLine(it, items(day), schedule) }
    }
    val money = if (local.briefingOn || local.weekOn) readBudget() else null
    return EveningNotifications.plan(
      now,
      schedule,
      local,
      local,
      nights,
      lastSpotSaved(),
      working(),
      briefing = { day ->
        val at = day.atStartOfBriefing()
        Briefing.morning(at, items(day), classes[day].orEmpty(), summaryMoney(money, at, now.date, week = false), study[day])
      },
      week = { day ->
        val at = day.atStartOfWeek()
        Briefing.week(at, items(day), summaryMoney(money, at, now.date, week = true))
      },
      limit = limit,
    )
  }

  /** A planned notification the system showed, by its id, so it isn't sent again. */
  fun delivered(id: String): Boolean = EveningNotifications.delivered(id, local, local)

  /** Tonight's checklist, during the wind-down only. */
  suspend fun tonight(): BedtimeStatus? {
    val now = clock()
    val schedule = bedtimeSchedule()
    val morning = schedule.plan(now).morning
    return BedtimeRoutine.status(schedule, now, marks(morning), lastSpotSaved())
  }

  /** Settings' line about tonight. */
  suspend fun describeTonight(): String {
    val now = clock()
    val schedule = bedtimeSchedule()
    val plan = schedule.plan(now)
    return BedtimeRoutine.describeTonight(plan, BedtimeRoutine.status(schedule, now, marks(plan.morning), lastSpotSaved()))
  }

  /** Everything the evening's settings and Tonight card show, read at once. */
  suspend fun snapshot(): EveningSnapshot {
    val now = clock()
    val schedule = bedtimeSchedule()
    val plan = schedule.plan(now)
    val status = BedtimeRoutine.status(schedule, now, marks(plan.morning), lastSpotSaved())
    return EveningSnapshot(
      tonightLine = BedtimeRoutine.describeTonight(plan, status),
      tonight = status,
      choices = choices(),
      settings = schedule.settings,
      weekly = weekly(),
      dates = dates().filter { it.date >= now.date },
      commuteMinutes = commuteMinutes(),
      hourlyRateCents = hourlyRateCents(),
      briefingOn = local.briefingOn,
      weekOn = local.weekOn,
    )
  }

  /** Checks a step off tonight's list or unchecks it, and says what's left, as the PC's Mark. */
  suspend fun markStep(step: String, done: Boolean, morning: LocalDate? = null): EveningReply {
    val now = clock()
    val schedule = bedtimeSchedule()
    val plan = schedule.plan(now)
    if (!plan.isSchoolNight) return EveningReply(BedtimeRoutine.NOTHING_TONIGHT, true)
    val steps = BedtimeRoutine.steps(schedule.settings)
    val match = BedtimeRoutine.match(steps, step) ?: return BedtimeRoutine.whichOne(steps)
    setMark(morning ?: plan.morning, match, done)
    val left = BedtimeRoutine.status(schedule, now, marks(plan.morning), lastSpotSaved())?.steps?.filter { !it.done }?.map { it.label }.orEmpty()
    return BedtimeRoutine.marked(match, done, left)
  }

  /** Not now: the bedtime reminder comes back in a little while, once. */
  suspend fun snooze(): EveningReply {
    val now = clock()
    val schedule = bedtimeSchedule()
    if (!schedule.plan(now).isSchoolNight) return EveningReply(BedtimeRoutine.NOTHING_TONIGHT, true)
    if (!schedule.settings.reminders) return EveningReply(BedtimeSwitch.OFF_REPLY, true)
    val minutes = schedule.settings.snoozeMinutes
    local.snoozedUntil = now.plusMinutes(minutes.toLong())
    return BedtimeRoutine.snoozed(minutes)
  }

  /** Skip tonight: no more bedtime reminders tonight. The next night starts as usual. */
  suspend fun skip(morning: LocalDate? = null): EveningReply {
    val now = clock()
    val plan = bedtimeSchedule().plan(now)
    if (!plan.isSchoolNight) return EveningReply(BedtimeRoutine.NOTHING_TONIGHT, true)
    local.skipNight(morning ?: plan.morning)
    return EveningReply(BedtimeRoutine.SKIPPED)
  }

  fun setBriefingOn(on: Boolean) {
    local.briefingOn = on
  }

  fun setWeekOn(on: Boolean) {
    local.weekOn = on
  }

  // Preferences that sync

  suspend fun preference(key: String): String? = dao.preference(PreferenceEntity.uidFor(key))?.value

  fun observePreference(key: String): Flow<String?> =
    dao.observePreferences().map { rows -> rows.firstOrNull { it.uid == PreferenceEntity.uidFor(key) }?.value }

  suspend fun setPreference(key: String, value: String) {
    val uid = PreferenceEntity.uidFor(key)
    write {
      val row = dao.preference(uid)
      if (row == null) dao.insertPreference(PreferenceEntity(value = value, uid = uid)) else if (row.value != value) dao.updatePreference(row.copy(value = value))
    }
  }

  private fun WorkHoursEntity.toWeekly(): WeeklyHours? {
    val d = Work.readDay(day) ?: return null
    return runCatching { WeeklyHours(d, StoredForms.readTime(startTime)!!, StoredForms.readTime(endTime)!!) }.getOrNull()
  }

  private fun WorkDateEntity.toDate(): WorkDate? =
    runCatching { WorkDate(LocalDate.parse(workDate), StoredForms.readTime(startTime), StoredForms.readTime(endTime)) }.getOrNull()

  private fun LocalDate.atStartOfBriefing(): LocalDateTime = LocalDateTime(this, Summaries.BRIEFING_TIME)

  private fun LocalDate.atStartOfWeek(): LocalDateTime = LocalDateTime(this, Summaries.WEEK_TIME)

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }

  companion object {
    /** The kinds that are rows on To do. */
    val TODO_KINDS = listOf("Task", "Deadline", "Reminder", "Event", "Exam")
  }
}
