package io.github.dl4p1n.waypoint.data

import androidx.room.RoomDatabase
import androidx.room.migration.Migration

/**
 * Every change to the database's shape since it became shared code, oldest first. Both phones run these: the iPhone
 * has had the database since version [FIRST_SHARED_VERSION] and has no other migrations, so a change that isn't here
 * leaves every iPhone unable to open its own data after the update ("A migration from 16 to 17 was required but not
 * found"). The Android app's Migrations.kt holds the older ones, 1 to 16, which only Android ever needed.
 *
 * To add one: write it as its own object and override `migrate(connection: SQLiteConnection)`, the form that works on
 * the iPhone's bundled SQLite and on Android's own; add it to [ALL]; raise [WaypointDatabase.VERSION] by one. Write it
 * so it stands alone (IF NOT EXISTS and so on), as the older ones do. SharedMigrationsTest then opens a file of every
 * version an iPhone can hold through the real builder and checks its rows are still there.
 */
object SharedMigrations {
  /** The version the database had when the iPhone first got it. No iPhone holds an older file. */
  const val FIRST_SHARED_VERSION = 16

  val ALL: Array<Migration> = arrayOf()
}

/**
 * Adds [SharedMigrations.ALL] for a phone that opens the database through a driver: the iPhone, and the JVM the shared
 * tests run on. The Android app adds them at the end of its own Migrations.ALL.
 */
internal fun RoomDatabase.Builder<WaypointDatabase>.withSharedMigrations(): RoomDatabase.Builder<WaypointDatabase> = addMigrations(*SharedMigrations.ALL)
