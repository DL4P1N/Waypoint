package io.github.dl4p1n.waypoint.data.sync

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.SupportSQLiteConnection
import io.github.dl4p1n.waypoint.sync.engine.ConnectionSql
import io.github.dl4p1n.waypoint.sync.engine.SyncSql
import kotlinx.coroutines.runBlocking

/**
 * The shared sync engine's SQL ([SyncSql]) on Android's own SQLite, for the few places that hold a
 * SupportSQLiteDatabase rather than Room's connection: the database's open callback and a restore from a backup, both
 * inside a transaction already on this thread. [block] runs on the calling thread, so it stays in that transaction.
 */
fun <T> SupportSQLiteDatabase.withSyncSql(block: suspend (SyncSql) -> T): T {
  val sql = ConnectionSql(SupportSQLiteConnection(this))
  return runBlocking { block(sql) }
}

/** sync/schema.json, packed as an asset from the repo's own copy. */
fun loadSyncSchema(context: Context): SyncSchema = SyncSchema.parse(context.assets.open("sync/schema.json").bufferedReader().use { it.readText() })
