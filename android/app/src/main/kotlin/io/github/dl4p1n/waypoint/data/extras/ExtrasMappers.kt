package io.github.dl4p1n.waypoint.data.extras

import io.github.dl4p1n.waypoint.core.FeedbackEntry
import io.github.dl4p1n.waypoint.core.Formats

/* The shared feedback rows (ExtrasEntities.kt in the shared module) as the Android app reads them. Doses' and Waiting on's are read by the shared doses.toTaken and waiting.toWaiting. */

fun FeedbackEntity.toEntry() = FeedbackEntry(id, Formats.readMoment(at)!!, feature, itemTitle, note)
