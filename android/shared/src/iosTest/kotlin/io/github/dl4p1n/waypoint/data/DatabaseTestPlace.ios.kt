package io.github.dl4p1n.waypoint.data

import kotlin.random.Random
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory

@OptIn(ExperimentalForeignApi::class)
internal actual fun databaseTestPlace(): DatabasePlace? {
  val folder = NSTemporaryDirectory().trimEnd('/') + "/waypoint-db-" + Random.nextLong(0, Long.MAX_VALUE)
  check(NSFileManager.defaultManager.createDirectoryAtPath(folder, withIntermediateDirectories = true, attributes = null, error = null)) {
    "Couldn't make $folder"
  }
  return DatabasePlace(folder)
}
