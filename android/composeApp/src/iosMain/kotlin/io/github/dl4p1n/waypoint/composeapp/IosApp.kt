package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.composeapp.sync.IosSync
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import kotlinx.coroutines.MainScope

/**
 * What lasts as long as the app's process, for the screen (MainViewController) and background refresh alike, so
 * there's only ever one database open: the database, the app's scope, and PC sync. Used on the main thread.
 */
object IosApp {
  val scope = MainScope()

  private var db: WaypointDatabase? = null

  /** The app's database in Documents/waypoint.db, opened the first time it's asked for. */
  fun database(place: DatabasePlace = DatabasePlace()): WaypointDatabase = db ?: waypointDatabaseBuilder(place).build().also { db = it }

  /** PC sync. After a sync merges something in, the notifications are planned again. */
  val sync: IosSync by lazy { IosSync(database(), scope, afterSync = ::refillNotifications) }

  /**
   * Plans the notifications again from what's in the database now. The iPhone has no notifications of its own yet;
   * when they come, this is where a sync and a change in Settings tell them.
   */
  suspend fun refillNotifications() {}

  /** One background refresh: a sync with the PC when paired, which refills the notifications if it merged anything. */
  suspend fun backgroundWork() {
    sync.syncIfPaired()
  }
}
