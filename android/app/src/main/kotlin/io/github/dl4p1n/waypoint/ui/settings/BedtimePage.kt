package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageScaffold

/** Bedtime on its own page, from More: tonight's plan and the same settings as Settings, Bedtime. */
@Composable
fun BedtimePage() {
  PageScaffold(title = "Bedtime") { padding ->
    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = PageMargins.Start, end = PageMargins.End, bottom = 28.dp)) {
      BedtimeSection(titled = false)
    }
  }
}
