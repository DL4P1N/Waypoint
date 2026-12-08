package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/** Page margins, from the PC's 28 left and 24 right, made phone sized. */
object PageMargins {
  val Start = 20.dp
  val End = 16.dp
}

/** A page's big title, the PC's Light column title ("Up next", "History"). Sentence case, never capitals. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.headlineSmall,
    color = WaypointTheme.colors.text,
    modifier = modifier.semantics { heading() },
  )
}

/**
 * A quiet group heading over rows ("Today", "Overdue", "Purchases"): Regular, in secondary text, 20 dp above and
 * 8 dp below, as on the PC. Overdue is just another heading: never red and never counted.
 */
@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = WaypointTheme.colors.secondaryText,
    modifier =
      modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 20.dp, bottom = 8.dp).semantics { heading() },
  )
}

/** A smaller heading inside a group ("Scheduled", "To do") or over a field. */
@Composable
fun SubHeading(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.labelMedium,
    color = WaypointTheme.colors.secondaryText,
    modifier = modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 4.dp, bottom = 4.dp).semantics { heading() },
  )
}

/** A Settings section's title ("Look", "Bedtime"): SemiBold, white, 26 dp above, as in the PC's Settings. */
@Composable
fun SettingsSectionTitle(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.titleMedium,
    color = WaypointTheme.colors.text,
    modifier = modifier.fillMaxWidth().padding(top = 26.dp, bottom = 10.dp).semantics { heading() },
  )
}

/** A quiet note under a setting or a form, in secondary text. */
@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText, modifier = modifier.padding(top = 6.dp))
}
