package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** A notification the evening and morning checks send. */
sealed interface EveningNotice {
  /**
   * A bedtime stage: its [headline] and [text], whether it offers Save my spot, and the wind-down step it reminds
   * about, which gets a "Done: <step>" button. [morning] is the night's morning, for Skip tonight and the step.
   */
  data class Stage(
    val task: BedtimeTask,
    val headline: String,
    val text: String,
    val morning: LocalDate,
    val saveSpot: Boolean,
    val step: String?,
  ) : EveningNotice {
    /** Not now is on the bedtime stage itself, as the PC's snooze button. */
    val snoozes: Boolean get() = task == BedtimeTask.Bed
  }

  data class Summary(val title: String, val text: String, val week: Boolean) : EveningNotice
}

/** The switches and the last summaries sent, as [EveningPlan] needs them. */
interface SummaryLog {
  val briefingOn: Boolean
  val weekOn: Boolean
  var lastBriefing: LocalDate?
  var lastWeek: LocalDate?
}

/**
 * The PC's evening and morning checks (WaypointWorker.Checks.cs: CheckBedtime, CheckBriefing, CheckWeeklyReset) for
 * one moment: what to send now, and when to look again. Bedtime only ever sends notifications: nothing is locked,
 * and every stage can be skipped for the night. The clock is passed in.
 */
class EveningPlan(private val schedule: BedtimeSchedule, private val log: BedtimeLog, private val summaries: SummaryLog) {
  private val reminders = BedtimeReminders(schedule, log)

  /**
   * What's due at [now], marked as sent. [lastSpotSaved] is when a spot was last saved, [working] the task in progress,
   * if any. The summaries are built only when they're due.
   */
  fun due(now: LocalDateTime, lastSpotSaved: LocalDateTime?, working: String?, briefing: () -> String, week: () -> String): List<EveningNotice> {
    val out = ArrayList<EveningNotice>()
    reminders.check(now)?.let { reminder ->
      val spotSaved = schedule.windDown(now)?.let { lastSpotSaved != null && !lastSpotSaved.isBefore(it.start) } == true
      if (!BedtimeRoutine.skips(reminder, spotSaved)) {
        val (headline, text) = BedtimeRoutine.describe(reminder, spotSaved, working, schedule.settings)
        out +=
          EveningNotice.Stage(
            reminder.task,
            headline,
            text,
            reminder.plan.morning,
            BedtimeRoutine.offersSaveSpot(reminder, spotSaved),
            BedtimeRoutine.stepName(reminder.task, schedule.settings),
          )
      }
    }
    val quiet = schedule.isQuiet(now)
    val today = now.date
    if (summaries.briefingOn && Summaries.briefingDue(now, summaries.lastBriefing, quiet)) {
      val text = briefing()
      summaries.lastBriefing = today
      out += EveningNotice.Summary(Briefing.MORNING_TITLE, text, week = false)
    }
    if (summaries.weekOn && Summaries.weekDue(now, summaries.lastWeek, quiet)) {
      val text = week()
      summaries.lastWeek = Summaries.weekOf(today)
      out += EveningNotice.Summary(Briefing.WEEK_TITLE, text, week = true)
    }
    return out
  }

  /** When to look again, strictly after [now]: the next stage or snooze, the next summary, or the end of a quiet night. */
  fun nextAt(now: LocalDateTime): LocalDateTime? {
    val times = ArrayList<LocalDateTime>()
    reminders.nextAt(now)?.let(times::add)
    if (summaries.briefingOn) times += Summaries.nextBriefing(now, summaries.lastBriefing)
    if (summaries.weekOn) times += Summaries.nextWeek(now)
    if (schedule.isQuiet(now)) schedule.plan(now).nightEnds.takeIf { it.isAfter(now) }?.let(times::add)
    return times.minOrNull()
  }
}
