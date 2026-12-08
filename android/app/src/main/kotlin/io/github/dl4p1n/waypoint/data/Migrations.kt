package io.github.dl4p1n.waypoint.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Every change to the database's shape, oldest first. Each one stands alone (IF NOT EXISTS and so on) so it can be
 * renumbered when work from several branches comes together. To add one: write it as its own object, add it to
 * [ALL], and raise WaypointDatabase.VERSION by one.
 */
object Migrations {
  /** Version 2: every row gets a lasting uid and a changed_at, and deletes leave a tombstone, ready for sync. */
  val SYNC_READY =
    object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        for (table in listOf("items", "reminders", "item_history")) addSyncColumns(db, table)
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `tombstones` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "`table_name` TEXT NOT NULL, `uid` TEXT NOT NULL, `deleted_at` TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_tombstones_table_name_uid` ON `tombstones` (`table_name`, `uid`)")
      }
    }

  /**
   * Version 3: To do's filters, as on the PC: the todo_filters table, and items.filter_id for the filter an item is
   * filed under. It checks before adding the column, so it can be renumbered.
   */
  val TODO_FILTERS =
    object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `todo_filters` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
            "`source` TEXT NOT NULL, `position` INTEGER NOT NULL DEFAULT 0, `removed_at` TEXT, `uid` TEXT NOT NULL DEFAULT '', " +
            "`changed_at` TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_todo_filters_uid` ON `todo_filters` (`uid`)")
        if ("filter_id" !in columnsOf(db, "items")) db.execSQL("ALTER TABLE `items` ADD COLUMN `filter_id` INTEGER")
      }
    }

  val ALL: Array<Migration> = arrayOf(SYNC_READY, TODO_FILTERS)

  /** A table's column names. */
  fun columnsOf(db: SupportSQLiteDatabase, table: String): Set<String> =
    db.query("PRAGMA table_info(`$table`)").use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) } }

  /**
   * Adds uid and changed_at to a table that has rows already, giving each row its own new uid. Use it in the
   * migration that brings an older table into sync; a new table gets both columns in its CREATE TABLE.
   */
  fun addSyncColumns(db: SupportSQLiteDatabase, table: String) {
    val columns = db.query("PRAGMA table_info(`$table`)").use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) } }
    if ("uid" !in columns) db.execSQL("ALTER TABLE `$table` ADD COLUMN `uid` TEXT NOT NULL DEFAULT ''")
    if ("changed_at" !in columns) db.execSQL("ALTER TABLE `$table` ADD COLUMN `changed_at` TEXT NOT NULL DEFAULT ''")
    db.execSQL("UPDATE `$table` SET uid = ${Sync.NEW_UID_SQL} WHERE uid = ''")
    db.execSQL("UPDATE `$table` SET changed_at = ${Sync.NOW_SQL} WHERE changed_at = ''")
    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_${table}_uid` ON `$table` (`uid`)")
  }
}
