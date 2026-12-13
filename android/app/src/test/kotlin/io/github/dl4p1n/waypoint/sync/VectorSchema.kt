package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncSchema

/** sync/schema.json, read once for the phone-side tests. The hlc and merge vectors run in the shared module. */
object VectorSchema {
  val schema: SyncSchema by lazy { SyncSchema(SyncFiles.schema) }
}
