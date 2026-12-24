package io.github.dl4p1n.waypoint.data.evening

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.home.NightAhead
import io.github.dl4p1n.waypoint.core.prefs.SharedPreferencesKeyValues
import io.github.dl4p1n.waypoint.evening.BriefingClass
import io.github.dl4p1n.waypoint.evening.BusyTime
import io.github.dl4p1n.waypoint.evening.EveningCalendar
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.MorningCommitment
import io.github.dl4p1n.waypoint.evening.busyOn
import java.time.ZoneId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toJavaZoneId
import kotlinx.datetime.toLocalDateTime

/*
 * The Android pieces around the shared evening (io.github.dl4p1n.waypoint.evening's EveningStore): the regular schedule
 * and calendars as ScheduleRepository joins them, this phone's own evening values in SharedPreferences, and Home's
 * night ahead. Posting, the alarm and "PC in use, post quietly" are EveningNotifier's and WaypointApp's.
 */

/**
 * Where bedtime and the briefing learn what's on: the regular schedule and calendar, joined by main's Commitments.
 * Return null when there's nothing to go on.
 */
fun interface ScheduleSource {
  suspend fun commitments(zone: ZoneId): Commitments?
}

/** [EveningCalendar] from the app's [ScheduleSource] (ScheduleRepository), read in the shared code's zone. */
class ScheduleEveningCalendar(private val schedule: ScheduleSource) : EveningCalendar {
  override suspend fun firstMorning(day: LocalDate, zone: TimeZone): MorningCommitment? =
    schedule.commitments(zone.toJavaZoneId())?.firstOn(day, planNightOnly = true)?.let { MorningCommitment.of(it.start, it.title, it.travelMinutes, zone) }

  override suspend fun firstMornings(days: List<LocalDate>, zone: TimeZone): Map<LocalDate, MorningCommitment?> {
    val commitments = schedule.commitments(zone.toJavaZoneId())
    return days.associateWith { day -> commitments?.firstOn(day, planNightOnly = true)?.let { MorningCommitment.of(it.start, it.title, it.travelMinutes, zone) } }
  }

  override suspend fun classesOn(day: LocalDate, zone: TimeZone): List<BriefingClass> =
    schedule.commitments(zone.toJavaZoneId())?.on(day).orEmpty().filter { it.type == EventType.Class }.map { BriefingClass(it.title, it.start.toLocalDateTime(zone).time) }

  override suspend fun busyOn(day: LocalDate, zone: TimeZone): List<BusyTime> = schedule.commitments(zone.toJavaZoneId())?.busyOn(day, zone).orEmpty()
}

/** This phone's evening values, as they've always been kept on Android. */
object EveningPrefs {
  /** The SharedPreferences file, as before the evening was shared. */
  const val FILE = "evening"

  /** Where the Android app kept the stages it sent, as a string set, before the shared [EveningLocal.SENT] text. */
  const val OLD_SENT = "bedtime_sent"

  /**
   * [EveningLocal] on [prefs]. Stages sent under the old string set are taken in once and the set removed, so none
   * is sent again and nothing else changes: the snooze, the summaries' switches and when they last went keep their keys.
   */
  fun local(prefs: SharedPreferences): EveningLocal {
    val local = EveningLocal(SharedPreferencesKeyValues(prefs))
    val old = runCatching { prefs.getStringSet(OLD_SENT, null) }.getOrNull()
    if (old != null) {
      local.adoptSent(old)
      prefs.edit().remove(OLD_SENT).apply()
    }
    return local
  }
}

/** The night ahead for Home and More: its plan, and when the first wind-down stage starts. */
suspend fun EveningStore.nightAhead(): NightAhead {
  val schedule = bedtimeSchedule()
  val plan = schedule.plan(now())
  return NightAhead(plan, schedule.stages(plan).firstOrNull()?.second?.toJavaLocalDateTime())
}
