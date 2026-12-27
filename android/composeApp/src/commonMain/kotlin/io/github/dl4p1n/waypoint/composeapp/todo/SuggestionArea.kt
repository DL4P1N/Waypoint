package io.github.dl4p1n.waypoint.composeapp.todo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.suggest.EnergyLevel
import io.github.dl4p1n.waypoint.suggest.EnergyPicks
import io.github.dl4p1n.waypoint.suggest.SuggestionCard
import io.github.dl4p1n.waypoint.suggest.SuggestionModel

/**
 * The suggestion at the top of To do, as the Android app's SuggestionArea: one thing to do next and why, with Not now
 * and Start, or what's going on while a class or shift runs; then the row of buttons (Start, I have 15 minutes, Low
 * energy, Save my spot). The card steps aside while a session is going, whose own card sits above this. All of it is
 * worked out by [model]; nothing is decided here.
 */
@Composable
fun SuggestionArea(model: SuggestionModel, onSaveSpot: (() -> Unit)?, modifier: Modifier = Modifier) {
  val state by model.state.collectAsState()
  val colors = WaypointTheme.colors
  Column(modifier.fillMaxWidth()) {
    // The card folds open and away; a new pick fades up in place of the last.
    Appearing(state?.takeIf { it.showsCard }) { card ->
      Box(
        Modifier
          .fillMaxWidth()
          .padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp)
          .background(colors.surface)
          .border(1.dp, colors.rule)
          .padding(start = 14.dp, end = 4.dp),
      ) {
        Changing(card.pick to card.busyLine) { (pick, busyLine) ->
          Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = if (pick == null) 12.dp else 4.dp, end = 4.dp)) {
            if (pick == null) {
              Words(busyLine.orEmpty(), WaypointTheme.type.bodyMedium, color = colors.secondaryText)
            } else {
              Words(pick.item.title, WaypointTheme.type.bodyLarge, maxLines = 3)
              if (pick.reason.isNotEmpty()) Words(pick.reason, WaypointTheme.type.bodyMedium, Modifier.padding(top = 2.dp), color = colors.secondaryText)
              Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                LinkButton(SuggestionCard.NOT_NOW, model::notNow)
                OutlinedButton(SuggestionCard.START, model::start, Modifier.padding(start = 6.dp), small = true)
              }
            }
          }
        }
      }
    }
    // Each button carries its own gap, so the row's Start leaves none behind when it steps aside for the card's.
    val gap = Modifier.padding(end = 8.dp)
    FlowRow(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Reveal(state?.showsStart == true, sideways = true) {
        OutlinedButton(SuggestionCard.START, { model.rowStart() }, gap, small = true)
      }
      OutlinedButton(EnergyPicks.FIFTEEN, { model.energy(EnergyLevel.FifteenMinutes) }, gap, small = true)
      OutlinedButton(EnergyPicks.LOW_ENERGY, { model.energy(EnergyLevel.LowEnergy) }, gap, small = true)
      if (onSaveSpot != null) OutlinedButton(SuggestionCard.SAVE_SPOT, onSaveSpot, gap, small = true)
    }
  }
}
