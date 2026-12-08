package io.github.dl4p1n.waypoint.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The tables for reminder cards, Start sessions and saved spots, and the two reminder columns for a card that comes
 * back once. Each statement stands on its own, so this can be renumbered when other changes land first.
 */
object CardsAndSessions {
  val statements =
    listOf(
      "CREATE TABLE IF NOT EXISTS `activation_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, `item_id` INTEGER, `task_title` TEXT NOT NULL, `action` TEXT NOT NULL, `status` TEXT NOT NULL, `started_at` TEXT NOT NULL, `begun_at` TEXT, `ended_at` TEXT, `stopping_note` TEXT, `resource` TEXT, `method` TEXT NOT NULL, `step_id` INTEGER, `queue` TEXT NOT NULL, `prompt_at` TEXT, `prompt_kind` TEXT, `smaller_count` INTEGER NOT NULL, `touched_at` TEXT, `went_stale` INTEGER NOT NULL, `changed_at` TEXT NOT NULL, `deleted` INTEGER NOT NULL)",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_activation_sessions_uid` ON `activation_sessions` (`uid`)",
      "CREATE INDEX IF NOT EXISTS `index_activation_sessions_item_id` ON `activation_sessions` (`item_id`)",
      "CREATE INDEX IF NOT EXISTS `index_activation_sessions_status` ON `activation_sessions` (`status`)",
      "CREATE TABLE IF NOT EXISTS `handoffs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, `project` TEXT NOT NULL, `stopped` TEXT, `next` TEXT, `links` TEXT NOT NULL, `thoughts` TEXT NOT NULL, `created_at` TEXT NOT NULL, `changed_at` TEXT NOT NULL, `deleted` INTEGER NOT NULL)",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_handoffs_uid` ON `handoffs` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `reminder_cards` (`item_id` INTEGER NOT NULL, `shown_at` TEXT NOT NULL, `startable` INTEGER NOT NULL, `held` INTEGER NOT NULL, PRIMARY KEY(`item_id`))",
      "CREATE TABLE IF NOT EXISTS `after_this` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, `held_at` TEXT NOT NULL)",
    )

  fun migration(from: Int, to: Int) =
    object : Migration(from, to) {
      override fun migrate(db: SupportSQLiteDatabase) {
        val columns = db.query("PRAGMA table_info(reminders)").use { cursor ->
          buildSet { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
        }
        if ("came_back" !in columns) db.execSQL("ALTER TABLE reminders ADD COLUMN came_back INTEGER NOT NULL DEFAULT 0")
        if ("due_on" !in columns) db.execSQL("ALTER TABLE reminders ADD COLUMN due_on TEXT")
        statements.forEach(db::execSQL)
      }
    }
}
