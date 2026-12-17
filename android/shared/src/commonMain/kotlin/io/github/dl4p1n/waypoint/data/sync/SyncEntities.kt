package io.github.dl4p1n.waypoint.data.sync

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Sync's bookkeeping (docs/design/sync-design.md 1.5), the same four tables as the PC's. They're empty until the phone is
 * paired: sync_clock has its one row only while sync is on, and the sync triggers do nothing without it. Nothing here
 * is the user's data, so none of it has a uid or syncs itself.
 */

/** This device's clock and counters, one row. [epoch] names this database's feed, made again after a restore. */
@Entity(tableName = "sync_clock")
data class SyncClockEntity(
  @PrimaryKey val id: Int = 1,
  val device: String,
  val wall: Long,
  val counter: Int,
  val seq: Long,
  @ColumnInfo(defaultValue = "0") val applying: Int = 0,
  val epoch: String,
)

/** Every synced record this device knows, live or deleted. */
@Entity(tableName = "sync_rows", primaryKeys = ["table_name", "uid"], indices = [Index(value = ["seq"], name = "sync_rows_seq")])
data class SyncRowEntity(
  @ColumnInfo(name = "table_name") val tableName: String,
  val uid: String,
  val born: String,
  val hlc: String,
  val gone: String?,
  val seq: Long,
  val via: String?,
)

/** One row per group changed since birth, or with values this device has no column for. */
@Entity(tableName = "sync_fields", primaryKeys = ["table_name", "uid", "grp"])
data class SyncFieldEntity(
  @ColumnInfo(name = "table_name") val tableName: String,
  val uid: String,
  val grp: String,
  val stamp: String,
  val base: String?,
  val held: String?,
)

/** Whole records this device can't show yet, or waiting for a parent. */
@Entity(tableName = "sync_held", primaryKeys = ["table_name", "uid"])
data class SyncHeldEntity(
  @ColumnInfo(name = "table_name") val tableName: String,
  val uid: String,
  val record: String,
  @ColumnInfo(name = "waiting_for") val waitingFor: String?,
)
