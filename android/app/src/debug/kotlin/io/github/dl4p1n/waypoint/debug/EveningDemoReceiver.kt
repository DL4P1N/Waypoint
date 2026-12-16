package io.github.dl4p1n.waypoint.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.data.evening.EveningPrefs
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.Briefing
import io.github.dl4p1n.waypoint.evening.EveningNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinLocalTime

/**
 * Debug builds only. Made-up work hours and bedtime, for screenshots and trying it out:
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.EveningDemoReceiver --es mode seed|tonight|notify|clear
 * - seed: regular hours, a one-off shift, a day off, working from home, and named wind-down steps.
 * - tonight: also a shift that makes now part of tonight's wind-down, so the Tonight card shows.
 * - notify: the bedtime stage due now (after tonight), and the morning briefing and Sunday summary as they'd read.
 * - clear: takes all of it away again.
 */
class EveningDemoReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val data = app.evening
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        // The demo's sums are in java.time; the shared store takes kotlinx-datetime.
        val now = data.now().toJavaLocalDateTime().withSecond(0).withNano(0)
        val today = now.toLocalDate()
        when (intent.getStringExtra("mode")) {
          "clear" -> {
            app.database.openHelper.writableDatabase.apply {
              for (table in listOf("work_hours", "work_dates", "bedtime_marks", "preferences")) execSQL("DELETE FROM `$table`")
            }
            context.getSharedPreferences(EveningPrefs.FILE, Context.MODE_PRIVATE).edit().clear().commit()
          }
          "notify" -> {
            app.checkEvening()
            val items = data.openItems()
            app.eveningNotifier.summary(EveningNotice.Summary(Briefing.MORNING_TITLE, Briefing.build(now.toKotlinLocalDateTime(), items, data.classesOn(today.toKotlinLocalDate())), week = false))
            app.eveningNotifier.summary(EveningNotice.Summary(Briefing.WEEK_TITLE, Briefing.buildWeek(now.toKotlinLocalDateTime(), items), week = true))
          }
          else -> {
            data.setWeekly(listOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), t(8), t(16))
            data.setWeekly(listOf(DayOfWeek.MONDAY), t(12), t(17))
            data.addShift(today.plusDays(3).toKotlinLocalDate(), t(10), t(14))
            data.setDayOff(today.plusDays(6).toKotlinLocalDate())
            data.setWorkFromHome(true)
            data.setHourlyRate(2_100)
            var choices = BedtimeChoices(eveningStep = true, windDownStep = true, routineSteps = listOf("Lay out clothes"), eveningStepName = "Stretch", windDownStepName = "Read a chapter")
            if (intent.getStringExtra("mode") == "tonight") {
              // Bed 50 minutes from now, so the wind-down began 40 minutes ago: 5 hours of sleep and 45 to get ready.
              // Only a shift before noon sets a night, so early in the day bed is 10 minutes off with no time to get ready.
              val noon = now.toLocalDate().atTime(12, 0)
              val early = now.plusMinutes(50 + 5 * 60 + 45).isAfter(noon) && now.isBefore(noon)
              val bedtime = now.plusMinutes(if (early) 10 else 50)
              val ready = if (early) 0 else 45
              val start = bedtime.plusMinutes(5L * 60 + ready)
              data.addShift(start.toLocalDate().toKotlinLocalDate(), start.toLocalTime().toKotlinLocalTime(), start.toLocalTime().plusHours(4).toKotlinLocalTime())
              choices = choices.copy(sleepHours = 5.0, readyMinutes = ready, latestBedtime = BedtimeChoices.formatTime(bedtime.toLocalTime().plusHours(1).toKotlinLocalTime()))
            }
            data.setChoices(choices)
          }
        }
        app.alarms.rearm()
      } finally {
        pending.finish()
      }
    }
  }
}

private fun t(hour: Int) = LocalTime(hour, 0)
