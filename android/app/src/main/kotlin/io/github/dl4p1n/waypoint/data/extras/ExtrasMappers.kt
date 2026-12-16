package io.github.dl4p1n.waypoint.data.extras

import io.github.dl4p1n.waypoint.core.DoseTaken
import io.github.dl4p1n.waypoint.core.FeedbackEntry
import io.github.dl4p1n.waypoint.core.Formats

/* The shared Doses and feedback rows (ExtrasEntities.kt in the shared module) as the Android app reads them. Waiting on's are read by the shared waiting.toWaiting. */

fun DoseTakenEntity.toTaken() = DoseTaken(Formats.readDate(dueOn)!!, Formats.readMoment(takenAt)!!)

fun FeedbackEntity.toEntry() = FeedbackEntry(id, Formats.readMoment(at)!!, feature, itemTitle, note)
