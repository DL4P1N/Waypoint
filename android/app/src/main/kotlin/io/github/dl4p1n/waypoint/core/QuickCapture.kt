package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.capture.Capture as SharedCapture
import io.github.dl4p1n.waypoint.core.capture.CaptureResult as SharedResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture as SharedQuickCapture
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalDateTime

/** What quick capture made of a line. */
data class Capture(
  val kind: ItemKind,
  val title: String,
  val body: String? = null,
  val date: LocalDate? = null,
  val time: LocalTime? = null,
  val recurrence: Recurrence? = null,
  val repeatMinutes: Int? = null,
) {
  fun toItem(): Item = Item(0, kind, title, date, time, body = body, recurrence = recurrence, repeatMinutes = repeatMinutes)

  /** "Added Call the bank to To do, with no date". */
  val confirmation: String get() = Messages.added(kind, title, date, time, recurrence)
}

sealed interface CaptureResult {
  data object Empty : CaptureResult

  /** [more] is what to say besides the confirmation, from [QuickCapture.parseWhole]. */
  data class Added(val capture: Capture, val more: String? = null) : CaptureResult

  /** Something looked like a date or time but couldn't be one. Nothing is added, and the text stays to fix. */
  data class Hint(val message: String) : CaptureResult
}

/**
 * Reads a typed line the plain way, with no AI: the shared reader (QuickCapture in the shared module, which the iPhone
 * runs too, and whose notes list what it reads), with the Android app's java.time dates and times.
 */
object QuickCapture {
  fun parse(typed: String, now: LocalDateTime): CaptureResult = SharedQuickCapture.parse(typed, now.toKotlinLocalDateTime()).toApp()

  /** [parse] for a line kept as one item: the shared reader's parseWhole. */
  fun parseWhole(typed: String, now: LocalDateTime): CaptureResult = SharedQuickCapture.parseWhole(typed, now.toKotlinLocalDateTime()).toApp()

  private fun SharedResult.toApp(): CaptureResult =
    when (this) {
      SharedResult.Empty -> CaptureResult.Empty
      is SharedResult.Hint -> CaptureResult.Hint(message)
      is SharedResult.Added -> CaptureResult.Added(capture.toJava(), more)
    }

  /** The things in a line that holds several, each with its own day or time, or null when it's read as one. */
  fun parseApart(typed: String, now: LocalDateTime): List<Capture>? =
    SharedQuickCapture.parseApart(typed, now.toKotlinLocalDateTime())?.map { it.toJava() }

  private fun SharedCapture.toJava() =
    Capture(kind, title, body, date?.toJavaLocalDate(), time?.toJavaLocalTime(), recurrence, repeatMinutes)
}
