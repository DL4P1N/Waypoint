package io.github.dl4p1n.waypoint.data.evening

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.Synced
import kotlinx.coroutines.flow.Flow

/** One weekday's regular hours, with the PC's columns: day is the PC's DayOfWeek name ("Monday"), times are "HH:mm". */
@Entity(tableName = "work_hours", indices = [Index(value = ["uid"], unique = true)])
data class WorkHoursEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val day: String,
  @ColumnInfo(name = "start_time") val startTime: String,
  @ColumnInfo(name = "end_time") val endTime: String,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A one-off shift, or a day off when the times are null, with the PC's columns. */
@Entity(tableName = "work_dates", indices = [Index(value = ["uid"], unique = true), Index("work_date")])
data class WorkDateEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "work_date") val workDate: String,
  @ColumnInfo(name = "start_time") val startTime: String? = null,
  @ColumnInfo(name = "end_time") val endTime: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A step checked off for the night before [morning], with the PC's columns. Unchecking deletes the row. */
@Entity(tableName = "bedtime_marks", indices = [Index(value = ["uid"], unique = true), Index("morning")])
data class BedtimeMarkEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val morning: String,
  val step: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/**
 * A setting that syncs with the PC, one row per key, with uid pref:<key> as the PC makes it (docs/sync-design.md
 * 1.8): bedtime_choices, work_commute_minutes and hourly_rate from here, and whatever other listed keys the PC sends,
 * such as class_schedule. Settings that stay on this phone are kept in its SharedPreferences, never here.
 */
@Entity(tableName = "preferences", indices = [Index(value = ["uid"], unique = true)])
data class PreferenceEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val value: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  companion object {
    fun uidFor(key: String) = "pref:$key"
  }
}

@Dao
interface EveningDao {
  @Query("SELECT * FROM work_hours ORDER BY id") suspend fun weekly(): List<WorkHoursEntity>

  @Query("SELECT * FROM work_hours ORDER BY id") fun observeWeekly(): Flow<List<WorkHoursEntity>>

  @Query("DELETE FROM work_hours WHERE day = :day") suspend fun deleteWeekly(day: String)

  @Insert suspend fun insertWeekly(row: WorkHoursEntity): Long

  @Query("SELECT * FROM work_dates ORDER BY work_date, start_time") suspend fun dates(): List<WorkDateEntity>

  @Query("SELECT * FROM work_dates WHERE work_date >= :from ORDER BY work_date, start_time") fun observeDatesFrom(from: String): Flow<List<WorkDateEntity>>

  @Query("SELECT * FROM work_dates WHERE work_date = :date ORDER BY start_time") suspend fun datesOn(date: String): List<WorkDateEntity>

  @Query("DELETE FROM work_dates WHERE work_date = :date") suspend fun deleteDate(date: String): Int

  @Insert suspend fun insertDate(row: WorkDateEntity): Long

  @Query("SELECT step FROM bedtime_marks WHERE morning = :morning") suspend fun marks(morning: String): List<String>

  @Query("SELECT step FROM bedtime_marks WHERE morning = :morning") fun observeMarks(morning: String): Flow<List<String>>

  @Insert suspend fun insertMark(row: BedtimeMarkEntity): Long

  @Query("DELETE FROM bedtime_marks WHERE morning = :morning AND step = :step") suspend fun deleteMark(morning: String, step: String)

  /** Nights older than the ones kept, as the PC keeps 14. */
  @Query("DELETE FROM bedtime_marks WHERE morning < :oldest") suspend fun dropMarksBefore(oldest: String)

  @Query("SELECT * FROM preferences WHERE uid = :uid") suspend fun preference(uid: String): PreferenceEntity?

  @Query("SELECT * FROM preferences") fun observePreferences(): Flow<List<PreferenceEntity>>

  @Insert suspend fun insertPreference(row: PreferenceEntity): Long

  @Update suspend fun updatePreference(row: PreferenceEntity)

  @Query("SELECT * FROM items WHERE done = 0 AND canceled = 0 AND kind IN (:kinds) ORDER BY id")
  suspend fun openItems(kinds: List<String>): List<io.github.dl4p1n.waypoint.data.ItemEntity>
}

/** Version 8's tables, on their own so the migration can be renumbered. */
object EveningTables {
  val SQL: List<String> =
    listOf(
      "CREATE TABLE IF NOT EXISTS `work_hours` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `day` TEXT NOT NULL, " +
        "`start_time` TEXT NOT NULL, `end_time` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_work_hours_uid` ON `work_hours` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `work_dates` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `work_date` TEXT NOT NULL, " +
        "`start_time` TEXT, `end_time` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_work_dates_uid` ON `work_dates` (`uid`)",
      "CREATE INDEX IF NOT EXISTS `index_work_dates_work_date` ON `work_dates` (`work_date`)",
      "CREATE TABLE IF NOT EXISTS `bedtime_marks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `morning` TEXT NOT NULL, " +
        "`step` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_bedtime_marks_uid` ON `bedtime_marks` (`uid`)",
      "CREATE INDEX IF NOT EXISTS `index_bedtime_marks_morning` ON `bedtime_marks` (`morning`)",
      "CREATE TABLE IF NOT EXISTS `preferences` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `value` TEXT NOT NULL, " +
        "`uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_preferences_uid` ON `preferences` (`uid`)",
    )

  fun create(db: SupportSQLiteDatabase) = SQL.forEach(db::execSQL)
}
