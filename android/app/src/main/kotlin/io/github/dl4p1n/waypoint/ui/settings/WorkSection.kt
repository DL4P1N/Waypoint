package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle

/** Settings, Work. Its rows go here, under the title. */
@Composable
fun WorkSection() {
  Column {
    SettingsSectionTitle("Work")
    Note(Messages.NOTHING_YET)
  }
}
