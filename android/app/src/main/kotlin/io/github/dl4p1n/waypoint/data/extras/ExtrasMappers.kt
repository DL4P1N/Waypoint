package io.github.dl4p1n.waypoint.data.extras

import io.github.dl4p1n.waypoint.core.DoseTaken
import io.github.dl4p1n.waypoint.core.FeedbackEntry
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Waiting

/* The shared Doses, Waiting on and feedback rows (ExtrasEntities.kt in the shared module) as the Android app reads them. */

fun DoseTakenEntity.toTaken() = DoseTaken(Formats.readDate(dueOn)!!, Formats.readMoment(takenAt)!!)

fun WaitingOnEntity.toWaiting(title: String) =
  Waiting(
    itemId = itemId,
    title = title,
    who = who,
    topic = topic,
    since = Formats.readMoment(since)!!,
    followUpOn = Formats.readDate(followUpOn)!!,
    email = email,
    repliedAt = Formats.readMoment(repliedAt),
    replyFrom = replyFrom,
    replySubject = replySubject,
  )

fun FeedbackEntity.toEntry() = FeedbackEntry(id, Formats.readMoment(at)!!, feature, itemTitle, note)

fun WaitingRow.toWaiting() = wait.toWaiting(title)
