package io.github.dl4p1n.waypoint.data.evening

import androidx.sqlite.db.SupportSQLiteDatabase

/** Version 9's tables, on their own so the migration can be renumbered. */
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
