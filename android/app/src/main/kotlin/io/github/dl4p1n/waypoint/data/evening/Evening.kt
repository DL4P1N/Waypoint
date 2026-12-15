package io.github.dl4p1n.waypoint.data.evening

import io.github.dl4p1n.waypoint.core.evening.BedtimeRoutine
import io.github.dl4p1n.waypoint.core.evening.BedtimeStatus
import io.github.dl4p1n.waypoint.core.evening.Briefing
import io.github.dl4p1n.waypoint.core.evening.EveningNotice
import io.github.dl4p1n.waypoint.core.evening.EveningPlan
import io.github.dl4p1n.waypoint.core.evening.EveningReply
import java.time.LocalDate
import java.time.LocalDateTime

/** Where the evening's notifications go. The app's is EveningNotifier; tests keep a list. */
interface EveningNotices {
  /** A bedtime stage. [quiet] when the paired PC is in use and shows its own, so the phone doesn't buzz too. */
  fun stage(stage: EveningNotice.Stage, quiet: Boolean)

  fun summary(summary: EveningNotice.Summary)
}

/**
 * Bedtime, the morning briefing and the Sunday summary, put together: the alarm's check, the Tonight card, and its
 * buttons, each the same as the PC's (BedtimeRoutine.Mark, Snooze and Dismiss). Bedtime is gentle: notifications
 * only, nothing locked, and every night can be skipped.
 *
 * On a paired phone, a bedtime stage first asks the PC the hand-off's way ([pcInUse]). The PC shows its own stages
 * from the same synced settings, so when it's in use the phone posts its stage quietly instead of buzzing too.
 */
class Evening(
  private val repo: EveningRepository,
  private val notices: EveningNotices,
  private val lastSpotSaved: suspend () -> LocalDateTime? = { null },
  private val working: suspend () -> String? = { null },
  private val paired: suspend () -> Boolean = { false },
  private val pcInUse: suspend () -> Boolean = { false },
) {
  private suspend fun plan() = EveningPlan(repo.bedtimeSchedule(), repo.local, repo.local)

  /** Sends what's due now: a bedtime stage, the morning briefing, the Sunday summary. */
  suspend fun checkDue() {
    val now = repo.now()
    val plan = plan()
    val items = repo.openItems()
    val classes = repo.classesOn(now.toLocalDate())
    val due = plan.due(now, lastSpotSaved(), working(), briefing = { Briefing.build(now, items, classes) }, week = { Briefing.buildWeek(now, items) })
    for (notice in due) {
      when (notice) {
        is EveningNotice.Stage -> notices.stage(notice, quiet = runCatching { paired() && pcInUse() }.getOrDefault(false))
        is EveningNotice.Summary -> notices.summary(notice)
      }
    }
  }

  /** When the alarm should look again for the evening and the summaries. */
  suspend fun nextAt(): LocalDateTime? = plan().nextAt(repo.now())

  /** The night ahead for Home and More: its plan, and when the first wind-down stage starts. */
  suspend fun nightAhead(): io.github.dl4p1n.waypoint.core.home.NightAhead {
    val schedule = repo.bedtimeSchedule()
    val plan = schedule.plan(repo.now())
    return io.github.dl4p1n.waypoint.core.home.NightAhead(plan, schedule.stages(plan).firstOrNull()?.second)
  }

  /** Tonight's checklist, during the wind-down only. */
  suspend fun tonight(): BedtimeStatus? {
    val now = repo.now()
    val schedule = repo.bedtimeSchedule()
    val morning = schedule.plan(now).morning
    return BedtimeRoutine.status(schedule, now, repo.marks(morning), lastSpotSaved())
  }

  /** Settings' line about tonight. */
  suspend fun describeTonight(): String {
    val now = repo.now()
    val schedule = repo.bedtimeSchedule()
    val plan = schedule.plan(now)
    return BedtimeRoutine.describeTonight(plan, BedtimeRoutine.status(schedule, now, repo.marks(plan.morning), lastSpotSaved()))
  }

  /** Checks a step off tonight's list or unchecks it, and says what's left, as the PC's Mark. */
  suspend fun markStep(step: String, done: Boolean, morning: LocalDate? = null): EveningReply {
    val now = repo.now()
    val schedule = repo.bedtimeSchedule()
    val plan = schedule.plan(now)
    if (!plan.isSchoolNight) return EveningReply(BedtimeRoutine.NOTHING_TONIGHT, true)
    val steps = BedtimeRoutine.steps(schedule.settings)
    val match = BedtimeRoutine.match(steps, step) ?: return BedtimeRoutine.whichOne(steps)
    repo.setMark(morning ?: plan.morning, match, done)
    val left = BedtimeRoutine.status(schedule, now, repo.marks(plan.morning), lastSpotSaved())?.steps?.filter { !it.done }?.map { it.label }.orEmpty()
    return BedtimeRoutine.marked(match, done, left)
  }

  /** Not now: the bedtime reminder comes back in a little while, once. */
  suspend fun snooze(): EveningReply {
    val now = repo.now()
    val schedule = repo.bedtimeSchedule()
    if (!schedule.plan(now).isSchoolNight) return EveningReply(BedtimeRoutine.NOTHING_TONIGHT, true)
    val minutes = schedule.settings.snoozeMinutes
    repo.local.snoozedUntil = now.plusMinutes(minutes.toLong())
    return BedtimeRoutine.snoozed(minutes)
  }

  /** Skip tonight: no more bedtime reminders tonight. The next night starts as usual. */
  suspend fun skip(morning: LocalDate? = null): EveningReply {
    val now = repo.now()
    val plan = repo.bedtimeSchedule().plan(now)
    if (!plan.isSchoolNight) return EveningReply(BedtimeRoutine.NOTHING_TONIGHT, true)
    repo.local.skipNight(morning ?: plan.morning)
    return EveningReply(BedtimeRoutine.SKIPPED)
  }
}
