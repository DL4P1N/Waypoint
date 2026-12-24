package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import kotlinx.coroutines.launch

object SummariesTags {
  const val MORNING = "summaries-morning"
  const val SUNDAY = "summaries-sunday"
}

object SummariesWords {
  const val TITLE = "Morning and Sunday summaries"
  const val MORNING = "Morning briefing at 7:30 AM: today's classes, what's scheduled and due today and tomorrow, safe to spend, and what your budget needs attention for"
  const val SUNDAY = "Sunday summary at 6:00 PM: the week ahead's exams and deadlines, what your budget needs attention for, and your spending review"
  const val NOTE = "Both are put together on this phone. If it's off at the time, the briefing comes later that morning and the summary on Monday morning."
}

/**
 * Settings, Morning and Sunday summaries: the PC's briefing and weekly reset, as notifications on this phone. The
 * switches are this phone's own, so they never sync.
 */
@Composable
fun SummariesSection() {
  val app = WaypointApp.of(LocalContext.current)
  val local = app.evening.local
  var morning by remember { mutableStateOf(local.briefingOn) }
  var sunday by remember { mutableStateOf(local.weekOn) }
  SummariesSectionContent(
    morning = morning,
    sunday = sunday,
    onMorning = {
      local.briefingOn = it
      morning = it
      app.scope.launch { app.alarms.rearm() }
    },
    onSunday = {
      local.weekOn = it
      sunday = it
      app.scope.launch { app.alarms.rearm() }
    },
  )
}

@Composable
fun SummariesSectionContent(morning: Boolean, sunday: Boolean, onMorning: (Boolean) -> Unit, onSunday: (Boolean) -> Unit) {
  Column {
    SettingsSectionTitle(SummariesWords.TITLE)
    Note(SAVED_AS_YOU_GO)
    CheckRow(SummariesWords.MORNING, morning, onMorning, Modifier.testTag(SummariesTags.MORNING))
    CheckRow(SummariesWords.SUNDAY, sunday, onSunday, Modifier.testTag(SummariesTags.SUNDAY))
    Note(SummariesWords.NOTE)
  }
}
