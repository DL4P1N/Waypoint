package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle

/** Settings, Feedback: each "This didn't help", newest first, once cards can say it. The PC's words when empty. */
@Composable
fun FeedbackSection() {
  Column {
    SettingsSectionTitle("Feedback")
    Note("Nothing yet.")
  }
}
