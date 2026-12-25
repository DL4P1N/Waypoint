package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import kotlin.math.floor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime

/**
 * Sleep targets, in local time, as the PC's BedtimeSettings. The minutes on each stage count back from bedtime, and
 * null turns that stage off. The two wind-down steps are named by the user, and each gets its own reminder and
 * checklist line. The phone has no settings.json, so these defaults are the base its saved choices sit on.
 * Ported from the Android app's core.evening, with kotlinx-datetime.
 */
data class BedtimeSettings(
  val sleepHours: Double = 8.0,
  val readyMinutes: Int = 45,
  val eveningStepMinutes: Int? = 75,
  val windDownStepMinutes: Int? = 30,
  val latestBedtime: LocalTime? = null,
  val headsUpMinutes: Int? = 90,
  val saveSpotMinutes: Int? = 60,
  val routineMinutes: Int? = 45,
  val wrapUpMinutes: Int? = 15,
  val bedMinutes: Int? = 0,
  val snoozeMinutes: Int = 15,
  val quietAfterWrapUp: Boolean = false,
  val routineSteps: List<String>? = null,
  val lateCheckIns: Boolean = false,
  val eveningStepName: String? = DEFAULT_EVENING_STEP_NAME,
  val windDownStepName: String? = DEFAULT_WIND_DOWN_STEP_NAME,
  /** The Bedtime reminders switch ([BedtimeSwitch]). Off means no stage, snooze or wind-down list. */
  val reminders: Boolean = true,
) {
  /** The evening step's name as the checklist and cards show it. A blank name falls back to the default. */
  fun eveningStepLabel(): String = label(eveningStepName, DEFAULT_EVENING_STEP_NAME)

  /** The wind-down step's name as the checklist and cards show it. A blank name falls back to the default. */
  fun windDownStepLabel(): String = label(windDownStepName, DEFAULT_WIND_DOWN_STEP_NAME)

  private fun label(name: String?, fallback: String) = if (name.isNullOrBlank()) fallback else name.trim()

  companion object {
    const val DEFAULT_EVENING_STEP_NAME = "Evening step"
    const val DEFAULT_WIND_DOWN_STEP_NAME = "Wind-down step"
  }
}

/**
 * One night, ending a full night's sleep after bedtime. [first] is the morning's first commitment that plans the
 * night (a class, say), and [shift] is set when work is what sets the morning.
 */
data class BedtimePlan(
  val bedtime: LocalDateTime,
  val nightEnds: LocalDateTime,
  val first: MorningCommitment?,
  val shift: WorkShift? = null,
  val morning: LocalDate,
) {
  /** True if there's class or work the next morning. */
  val isSchoolNight: Boolean get() = shift != null || (first != null && first.start.time < NOON)

  /** What the morning is for, as it reads in a reminder. */
  val commitment: String? get() = if (shift != null) "work" else first?.title
}

/** The morning's first commitment, in the user's local time, and how long it takes to get there. */
data class MorningCommitment(val start: LocalDateTime, val title: String, val travelMinutes: Int) {
  val leaveAt: LocalDateTime get() = start.minusMinutes(travelMinutes.toLong())

  companion object {
    /** A commitment that starts at [start], read in [zone], as the Android app's MorningCommitment.of(Commitment, zone). */
    fun of(start: Instant, title: String, travelMinutes: Int, zone: TimeZone) = MorningCommitment(start.wallIn(zone), title, travelMinutes)
  }
}

/** The stretch of a night the wind-down covers. The Tonight card and routine checklist hang off this. */
data class WindDown(val plan: BedtimePlan, val start: LocalDateTime, val end: LocalDateTime)

enum class BedtimeTask {
  HeadsUp,
  SaveSpot,
  Routine,
  EveningStep,
  WindDownStep,
  WrapUp,
  Bed,

  /** Not a stage. Marked once late-night check-ins are over for the night, as on the PC. */
  LateCheckIns,
}

/**
 * Works back from the morning's first commitment or shift, and never later than the latest bedtime, as the PC's
 * BedtimeSchedule. [firstOn] is the day's first commitment that plans the night, and [firstShift] the day's first
 * work shift. Both are plain lookups, so the clock is always passed in.
 */
class BedtimeSchedule(
  var settings: BedtimeSettings,
  private val firstOn: (LocalDate) -> MorningCommitment? = { null },
  private val firstShift: (LocalDate) -> WorkShift? = { null },
) {
  /** The first night that isn't over yet, which may have started yesterday evening. */
  fun plan(now: LocalDateTime): BedtimePlan {
    val today = now.date
    val plan = forMorning(today)
    return if (now.isBefore(plan.nightEnds)) plan else forMorning(today.plusDays(1))
  }

  /** A night's stages with the time each is due, earliest first. Anything turned off is left out, and with Bedtime reminders off there are none. */
  fun stages(plan: BedtimePlan): List<Pair<BedtimeTask, LocalDateTime>> =
    if (!settings.reminders) emptyList()
    else listOf(
        BedtimeTask.HeadsUp to settings.headsUpMinutes,
        BedtimeTask.SaveSpot to settings.saveSpotMinutes,
        BedtimeTask.Routine to settings.routineMinutes,
        BedtimeTask.WrapUp to settings.wrapUpMinutes,
        BedtimeTask.Bed to settings.bedMinutes,
        BedtimeTask.EveningStep to settings.eveningStepMinutes,
        BedtimeTask.WindDownStep to settings.windDownStepMinutes,
      )
      .mapNotNull { (task, minutes) -> minutes?.let { task to plan.bedtime.minusMinutes(it.toLong()) } }
      .sortedBy { it.second }

  /** Tonight's wind-down, or null outside it and on nights with no morning to get up for. */
  fun windDown(now: LocalDateTime): WindDown? {
    val plan = plan(now)
    val stages = stages(plan)
    if (!plan.isSchoolNight || stages.isEmpty()) return null
    val start = stages.first().second
    val end = plan.bedtime.plusHours(1)
    return if (!now.isBefore(start) && now.isBefore(end)) WindDown(plan, start, end) else null
  }

  /** From the final wrap-up until morning, if turned on, when anything that can wait does. */
  fun isQuiet(now: LocalDateTime): Boolean {
    val plan = plan(now)
    return settings.quietAfterWrapUp &&
      plan.isSchoolNight &&
      !now.isBefore(plan.bedtime.minusMinutes((settings.wrapUpMinutes ?: 0).toLong())) &&
      now.isBefore(plan.nightEnds)
  }

  /** The night that ends on [morning]'s full night of sleep. */
  fun forMorning(morning: LocalDate): BedtimePlan {
    // Math.round: half rounds up.
    val sleepMinutes = floor(settings.sleepHours * 60 + 0.5).toLong()
    val latestTime = settings.latestBedtime ?: DEFAULT_LATEST_BEDTIME
    val latest = (if (latestTime.hour < 12) morning else morning.minusDays(1)).atTime(latestTime)

    val first = firstOn(morning)
    val firstLeave = first?.leaveAt
    val shift = firstShift(morning)?.takeIf { it.isMorning && !(firstLeave != null && !firstLeave.isAfter(it.leaveAt)) }

    var bedtime = latest
    (shift?.leaveAt ?: firstLeave)?.let { leaveAt ->
      val workedBack = leaveAt.minusMinutes(settings.readyMinutes.toLong()).minusMinutes(sleepMinutes)
      if (workedBack.isBefore(latest)) bedtime = workedBack
    }
    return BedtimePlan(bedtime, bedtime.plusMinutes(sleepMinutes), first, shift, morning)
  }

  companion object {
    val DEFAULT_LATEST_BEDTIME: LocalTime = LocalTime(1, 0)
  }
}

/** The stage to send now. [also] holds wind-down steps that came due while the phone wasn't checking. */
data class BedtimeReminder(val task: BedtimeTask, val plan: BedtimePlan, val also: List<BedtimeTask>? = null)

/** What's gone out tonight. It lives outside the app's memory, so a restart doesn't send anything twice. */
interface BedtimeLog {
  var snoozedUntil: LocalDateTime?

  fun wasSent(morning: LocalDate, task: BedtimeTask): Boolean

  fun markSent(morning: LocalDate, task: BedtimeTask)
}

class MemoryBedtimeLog : BedtimeLog {
  private val sent = HashSet<Pair<LocalDate, BedtimeTask>>()
  override var snoozedUntil: LocalDateTime? = null

  override fun wasSent(morning: LocalDate, task: BedtimeTask) = (morning to task) in sent

  override fun markSent(morning: LocalDate, task: BedtimeTask) {
    sent += morning to task
  }
}

/** Decides when to send the evening stages, once each, on nights before a morning class or shift. */
class BedtimeReminders(private val schedule: BedtimeSchedule, private val log: BedtimeLog = MemoryBedtimeLog()) {
  /**
   * The stage to send right now, if any. A phone that wakes late gets only the latest stage, not the pile, and past
   * bedtime it's too late for anything but the bedtime reminder itself.
   */
  fun check(now: LocalDateTime): BedtimeReminder? {
    val plan = schedule.plan(now)
    if (!plan.isSchoolNight || !schedule.settings.reminders) return null
    if (takeSnooze(now)) return BedtimeReminder(BedtimeTask.Bed, plan)
    if (!now.isBefore(plan.bedtime.plusMinutes(BED_STAGE_WINDOW.inWholeMinutes))) return null
    val due =
      schedule.stages(plan).filter { (task, at) ->
        !at.isAfter(now) && (now.isBefore(plan.bedtime) || task == BedtimeTask.Bed) && !log.wasSent(plan.morning, task)
      }
    if (due.isEmpty()) return null
    for ((task, _) in due) log.markSent(plan.morning, task)
    val also = due.dropLast(1).map { it.first }.filter { it == BedtimeTask.EveningStep || it == BedtimeTask.WindDownStep }
    return BedtimeReminder(due.last().first, plan, also.ifEmpty { null })
  }

  /**
   * When the next stage or snooze is due, strictly after [now], for the alarm. Nights with no morning to get up for
   * have nothing. Looks at tonight and the next two nights, which is always enough to reach the next one.
   */
  fun nextAt(now: LocalDateTime): LocalDateTime? {
    if (!schedule.settings.reminders) return null
    val times = ArrayList<LocalDateTime>()
    log.snoozedUntil?.takeIf { it.isAfter(now) }?.let(times::add)
    val today = now.date
    for (offset in 0L..2L) {
      val plan = schedule.forMorning(today.plusDays(offset))
      if (!plan.isSchoolNight) continue
      for ((task, at) in schedule.stages(plan)) {
        if (at.isAfter(now) && !log.wasSent(plan.morning, task) && (at.isBefore(plan.bedtime) || task == BedtimeTask.Bed)) times += at
      }
    }
    return times.minOrNull()
  }

  /** A snooze comes back once. One left over from a night that's over is dropped. */
  private fun takeSnooze(now: LocalDateTime): Boolean {
    val until = log.snoozedUntil ?: return false
    if (until.isAfter(now)) return false
    log.snoozedUntil = null
    return until.until(now) < BED_STAGE_WINDOW
  }

  companion object {
    val BED_STAGE_WINDOW: Duration = 30.minutes
  }
}
