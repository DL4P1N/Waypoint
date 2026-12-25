package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.atTime

/** What a planned notification is. */
enum class NotificationKind {
  /** A bedtime stage at its time. */
  Stage,

  /** The bedtime stage again, after Not now. */
  Snooze,

  /** The morning briefing. */
  Briefing,

  /** The Sunday summary. */
  Week,
}

/**
 * One notification to set ahead of time, for a phone that hands them to the system to deliver (the iPhone's
 * UNUserNotificationCenter) rather than waking up to check. [at] is local wall time. [id] is the same for the same
 * notification each time the list is made, so setting the list again replaces rather than doubles; it's also what
 * [EveningNotifications.delivered] reads back. [task], [morning], [saveSpot] and [step] are a stage's buttons, as
 * [EveningNotice.Stage]'s: Skip tonight and Done: <step> need the night's morning, Save my spot when [saveSpot], and
 * Not now when [snoozes].
 */
data class PlannedNotification(
  val id: String,
  val at: LocalDateTime,
  val title: String,
  val body: String,
  val kind: NotificationKind,
  val task: BedtimeTask? = null,
  val morning: LocalDate? = null,
  val saveSpot: Boolean = false,
  val step: String? = null,
) {
  val snoozes: Boolean get() = task == BedtimeTask.Bed
}

/**
 * The evening's notifications laid out ahead, from the same rules as [EveningPlan]: each bedtime stage once, at its
 * time, only on nights before a morning class or shift; the snooze's return; the briefing at 7:30 AM and the Sunday
 * summary at 6 PM, both held to the end of a quiet night when that's still in their hours. Gentle only: nothing here
 * locks anything, and a night skipped (all its stages marked sent) has nothing planned. Pure; the clock is passed in.
 *
 * Only what's strictly after [now] is listed. Anything due right now is [EveningPlan.due]'s (EveningStore.checkDue),
 * so a phone opening the app should check that first, then set this list.
 */
object EveningNotifications {
  /** The iPhone keeps at most 64 pending notifications per app. */
  const val MAX_PENDING = 64

  const val SNOOZE_ID = "bedtime:snooze"

  fun stageId(morning: LocalDate, task: BedtimeTask) = "bedtime:$morning:${task.name}"

  fun briefingId(day: LocalDate) = "briefing:$day"

  fun weekId(sunday: LocalDate) = "week:$sunday"

  /**
   * Everything to set for the [nights] nights from tonight and the summaries on those days, soonest first, at most
   * [limit]. [lastSpotSaved] quiets tonight's save-your-spot stage once a spot is saved in tonight's wind-down, and
   * [working] (the task in progress) is named in tonight's. [briefing] and [week] write a summary's text for its day;
   * they're called only for summaries that are planned.
   */
  fun plan(
    now: LocalDateTime,
    schedule: BedtimeSchedule,
    log: BedtimeLog,
    summaries: SummaryLog,
    nights: Int = 3,
    lastSpotSaved: LocalDateTime? = null,
    working: String? = null,
    briefing: (LocalDate) -> String = { "" },
    week: (LocalDate) -> String = { "" },
    limit: Int = MAX_PENDING,
  ): List<PlannedNotification> {
    val out = ArrayList<PlannedNotification>()
    val today = now.date
    val tonight = schedule.plan(now).morning

    log.snoozedUntil?.takeIf { it.isAfter(now) && schedule.settings.reminders }?.let { until ->
      val plan = schedule.plan(until)
      if (plan.isSchoolNight) {
        val (title, body) = BedtimeRoutine.describe(BedtimeReminder(BedtimeTask.Bed, plan), settings = schedule.settings)
        out += PlannedNotification(SNOOZE_ID, until, title, body, NotificationKind.Snooze, BedtimeTask.Bed, plan.morning)
      }
    }

    val mornings = (0 until nights.coerceAtLeast(0)).map { tonight.plusDays(it.toLong()) }
    for (morning in mornings) {
      val plan = schedule.forMorning(morning)
      if (!plan.isSchoolNight) continue
      val stages = schedule.stages(plan)
      val windDownStart = stages.firstOrNull()?.second
      val spotSaved = lastSpotSaved != null && windDownStart != null && !lastSpotSaved.isBefore(windDownStart)
      for ((task, at) in stages) {
        if (!at.isAfter(now) || log.wasSent(morning, task) || !(at.isBefore(plan.bedtime) || task == BedtimeTask.Bed)) continue
        val reminder = BedtimeReminder(task, plan)
        if (BedtimeRoutine.skips(reminder, spotSaved)) continue
        val (title, body) = BedtimeRoutine.describe(reminder, spotSaved, if (morning == tonight) working else null, schedule.settings)
        out +=
          PlannedNotification(
            stageId(morning, task),
            at,
            title,
            body,
            NotificationKind.Stage,
            task,
            morning,
            BedtimeRoutine.offersSaveSpot(reminder, spotSaved),
            BedtimeRoutine.stepName(task, schedule.settings),
          )
      }
    }

    val days = (0 until nights.coerceAtLeast(1)).map { today.plusDays(it.toLong()) }
    if (summaries.briefingOn) {
      for (day in days) {
        if (day == summaries.lastBriefing) continue
        val at = briefingAt(schedule, day) ?: continue
        if (at.isAfter(now)) out += PlannedNotification(briefingId(day), at, Briefing.MORNING_TITLE, briefing(day), NotificationKind.Briefing)
      }
    }
    if (summaries.weekOn) {
      for (day in days.filter { it.dayOfWeek == DayOfWeek.SUNDAY }) {
        if (day == summaries.lastWeek) continue
        val at = heldPastQuiet(schedule, day.atTime(Summaries.WEEK_TIME), day.plusDays(1).atTime(Summaries.WEEK_CUTOFF)) ?: continue
        if (at.isAfter(now)) out += PlannedNotification(weekId(day), at, Briefing.WEEK_TITLE, week(day), NotificationKind.Week)
      }
    }

    return out.sortedWith(compareBy<PlannedNotification> { it.at }.thenBy { it.id }).take(limit.coerceAtLeast(0))
  }

  /**
   * Marks a planned notification as gone out once the system showed it, so a later check on the phone doesn't send
   * it again: a stage is sent for its night, the snooze is used up, and a summary is sent for its day. False when
   * [id] isn't one of these.
   */
  fun delivered(id: String, log: BedtimeLog, summaries: SummaryLog): Boolean {
    if (id == SNOOZE_ID) {
      log.snoozedUntil = null
      return true
    }
    val parts = id.split(':')
    return runCatching {
        when {
          parts.size == 3 && parts[0] == "bedtime" -> {
            log.markSent(LocalDate.parse(parts[1]), BedtimeTask.valueOf(parts[2]))
            true
          }
          parts.size == 2 && parts[0] == "briefing" -> {
            summaries.lastBriefing = LocalDate.parse(parts[1])
            true
          }
          parts.size == 2 && parts[0] == "week" -> {
            summaries.lastWeek = LocalDate.parse(parts[1])
            true
          }
          else -> false
        }
      }
      .getOrDefault(false)
  }

  /** When [day]'s briefing goes out: its time, or the end of the quiet night it falls in; null when that's too late for it. */
  fun briefingAt(schedule: BedtimeSchedule, day: LocalDate): LocalDateTime? = heldPastQuiet(schedule, day.atTime(Summaries.BRIEFING_TIME), day.atTime(Summaries.BRIEFING_CUTOFF))

  /** A summary's time, or the end of the quiet night it falls in when that's before [cutoff]; null when it isn't. */
  private fun heldPastQuiet(schedule: BedtimeSchedule, at: LocalDateTime, cutoff: LocalDateTime): LocalDateTime? {
    val time = if (schedule.isQuiet(at)) schedule.plan(at).nightEnds else at
    return time.takeIf { it.isBefore(cutoff) }
  }
}
