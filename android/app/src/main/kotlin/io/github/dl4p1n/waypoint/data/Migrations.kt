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
   * Version 3: the Lists page's own lists and their entries, with the PC's columns. Shopping needs no table: its
   * entries are items of kind Shopping.
   */
  val LISTS =
    object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `lists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL COLLATE NOCASE, " +
            "`created_at` TEXT NOT NULL, `archived_at` TEXT, `position` INTEGER, `uid` TEXT NOT NULL DEFAULT '', " +
            "`changed_at` TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lists_name` ON `lists` (`name`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lists_uid` ON `lists` (`uid`)")
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `list_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `list_id` INTEGER NOT NULL, " +
            "`text` TEXT NOT NULL, `done` INTEGER NOT NULL, `done_at` TEXT, `added_at` TEXT NOT NULL, `removed_at` TEXT, " +
            "`position` INTEGER, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_list_entries_list_id` ON `list_entries` (`list_id`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_list_entries_uid` ON `list_entries` (`uid`)")
      }
    }

  val ALL: Array<Migration> = arrayOf(SYNC_READY, LISTS)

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
