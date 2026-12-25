package io.github.dl4p1n.waypoint.data.session

import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.session.JsonStrings
import io.github.dl4p1n.waypoint.core.session.SavedSpot
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.data.StoredForms

/* The shared session and saved spot rows (SessionEntities.kt in the shared module) as the Android app reads them. */

fun SessionEntity.toSession() =
  Session(
    id = id,
    itemId = itemId,
    taskTitle = taskTitle,
    action = action,
    status = SessionStatus.valueOf(status),
    startedAt = Formats.readMoment(startedAt)!!,
    begunAt = Formats.readMoment(begunAt),
    endedAt = Formats.readMoment(endedAt),
    stoppingNote = stoppingNote,
    resource = resource,
    method = method,
    stepId = stepId,
    queue = JsonStrings.read(queue),
    promptAt = Formats.readMoment(promptAt),
    promptKind = promptKind,
    smallerCount = smallerCount,
    touchedAt = Formats.readMoment(touchedAt),
    wentStale = wentStale,
  )

fun SessionEntity.Companion.of(session: Session) =
  SessionEntity(
    id = session.id,
    itemId = session.itemId,
    taskTitle = session.taskTitle,
    action = session.action,
    status = session.status.name,
    startedAt = Formats.storeMoment(session.startedAt)!!,
    begunAt = Formats.storeMoment(session.begunAt),
    endedAt = Formats.storeMoment(session.endedAt),
    stoppingNote = session.stoppingNote,
    resource = session.resource,
    method = session.method,
    stepId = session.stepId,
    queue = JsonStrings.write(session.queue),
    promptAt = Formats.storeMoment(session.promptAt),
    promptKind = session.promptKind,
    smallerCount = session.smallerCount,
    touchedAt = Formats.storeMoment(session.touchedAt),
    wentStale = session.wentStale,
  )

fun SavedSpotEntity.toSpot() =
  SavedSpot(id, project, stopped, next, JsonStrings.read(links), JsonStrings.read(thoughts), StoredForms.readMoment(createdAt)!!)
