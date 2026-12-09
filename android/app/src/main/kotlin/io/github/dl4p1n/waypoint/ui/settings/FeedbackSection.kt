package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Feedback
import io.github.dl4p1n.waypoint.core.FeedbackEntry
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch

object FeedbackSectionTags {
  const val ROWS = "settings-feedback-rows"
  const val CLEAR = "settings-feedback-clear"
  const val UNDO = "settings-feedback-undo"
}

/**
 * Settings, Feedback, as on the PC: each time This didn't help was chosen, newest first, with the line added if there
 * was one, and Clear all with Undo. Nothing else about how the app is used is kept.
 */
@Composable
fun FeedbackSection() {
  val app = WaypointApp.of(LocalContext.current)
  val entries by app.feedback.observe().collectAsStateWithLifecycle(emptyList())
  val scope = rememberCoroutineScope()
  var cleared by remember { mutableStateOf<List<io.github.dl4p1n.waypoint.data.extras.FeedbackEntity>?>(null) }
  FeedbackSection(
    entries = entries,
    clearedText = cleared?.let { Feedback.cleared(it.size) },
    onClear = { scope.launch { cleared = app.feedback.clear().takeIf { it.isNotEmpty() } } },
    onUndo = {
      val back = cleared
      cleared = null
      if (back != null) scope.launch { app.feedback.restore(back) }
    },
  )
}

@Composable
fun FeedbackSection(entries: List<FeedbackEntry>, clearedText: String?, onClear: () -> Unit, onUndo: () -> Unit) {
  Column {
    SettingsSectionTitle(Feedback.TITLE)
    clearedText?.let {
      Text(it, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText)
      LinkButton("Undo", onUndo, Modifier.offset(x = (-12).dp).testTag(FeedbackSectionTags.UNDO))
    }
    Note(Feedback.ABOUT)
    Column(Modifier.padding(top = 10.dp).testTag(FeedbackSectionTags.ROWS)) {
      entries.forEach { entry ->
        Text(Feedback.describe(entry), style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.text, modifier = Modifier.padding(bottom = 8.dp))
      }
    }
    if (entries.isEmpty()) {
      Note(Feedback.NOTHING_YET)
    } else {
      SecondaryButton(Feedback.CLEAR_ALL, onClear, Modifier.padding(top = 4.dp).testTag(FeedbackSectionTags.CLEAR))
    }
    Note(Feedback.ALSO_IN_BACKUPS, Modifier.padding(top = 8.dp))
  }
}
