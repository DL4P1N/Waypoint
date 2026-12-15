package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

/*
 * The shared repeat rules (Recurrence, in the shared module on kotlinx-datetime) with the Android app's java.time
 * dates. These only convert: the rules themselves are the shared ones the iPhone runs too.
 */

/** The first occurrence after [after], stepping on from [from], so missed ones don't pile up. */
fun Recurrence.next(from: LocalDate, after: LocalDate): LocalDate = next(from.toKotlinLocalDate(), after.toKotlinLocalDate()).toJavaLocalDate()

/** A repeat with its interval kept to at least one, and its day of the month taken from the first date. */
fun Recurrence.Companion.startingOn(unit: RecurrenceUnit, interval: Int, first: LocalDate): Recurrence =
  startingOn(unit, interval, first.toKotlinLocalDate())
