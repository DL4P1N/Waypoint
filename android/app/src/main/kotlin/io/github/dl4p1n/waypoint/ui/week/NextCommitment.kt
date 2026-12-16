package io.github.dl4p1n.waypoint.ui.week

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.core.calendar.NextCommitmentWords
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.ui.common.Figure
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlin.time.toKotlinInstant

object NextCommitmentTags {
  const val NEXT = "next-commitment"
}

/**
 * Home's "next" figure (gap #42): the next commitment's start time, with "next: CS 101" under it, and its day and
 * Leave by when they apply. Null when there's nothing coming up. It moves on each minute.
 */
@Composable
fun rememberNextCommitmentFigure(schedule: ScheduleRepository, now: () -> LocalDateTime): Figure? {
  val commitments by remember { schedule.observeCommitments(now().toLocalDate()) }.collectAsStateWithLifecycle(null)
  val time by produceState(now()) {
    while (true) {
      delay(60_000)
      value = now()
    }
  }
  val next = commitments?.next(time.atZone(ZoneId.systemDefault()).toInstant().toKotlinInstant()) ?: return null
  return nextCommitmentFigure(next, time)
}

/** The figure itself, for tests: "2:00" with a small "PM", over "next: CHEM 110 Lab". */
fun nextCommitmentFigure(next: Commitment, now: LocalDateTime): Figure {
  val time = NextCommitmentWords.figureTime(next)
  val (number, unit) = time.split(' ', limit = 2).let { it[0] to it.getOrNull(1) }
  return Figure(number, NextCommitmentWords.figureLabel(next, now), unit = unit, tag = NextCommitmentTags.NEXT)
}
