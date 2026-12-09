package io.github.dl4p1n.waypoint.ui.week

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.core.calendar.Commitment
import io.github.dl4p1n.waypoint.core.calendar.NextCommitmentWords
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.delay

object NextCommitmentTags {
  const val NEXT = "next-commitment"
}

/**
 * The top bar's next commitment, at the right after the date (gap #42): "Next: CS 101, today 9:00 AM" over
 * "ABC 100  ·  Leave by 8:40 AM". Nothing shows when there's nothing coming up. It moves on each minute.
 */
@Composable
fun NextCommitment(schedule: ScheduleRepository, now: () -> LocalDateTime) {
  val commitments by remember { schedule.observeCommitments(now().toLocalDate()) }.collectAsStateWithLifecycle(null)
  val time by produceState(now()) {
    while (true) {
      delay(60_000)
      value = now()
    }
  }
  val next = commitments?.next(time.atZone(ZoneId.systemDefault()).toInstant()) ?: return
  NextCommitmentText(next, time)
}

/** The two lines themselves, for tests. */
@Composable
fun NextCommitmentText(next: Commitment, now: LocalDateTime) {
  val colors = WaypointTheme.colors
  val title = NextCommitmentWords.title(next, now)
  val detail = NextCommitmentWords.detail(next)
  Column(
    Modifier.widthIn(max = 170.dp)
      .padding(end = 4.dp)
      .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(title, detail).joinToString(". ") }
      .testTag(NextCommitmentTags.NEXT),
    horizontalAlignment = Alignment.End,
  ) {
    Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
    detail?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End) }
  }
}
