package io.github.dl4p1n.waypoint.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Every change to the database's shape up to version 16, when it became shared code, oldest first. Only Android ever
 * held those versions. Each one stands alone (IF NOT EXISTS and so on) so it can be renumbered when work from several
 * branches comes together.
 *
 * A new one doesn't go here. It goes in the shared [SharedMigrations], which the iPhone runs too: one added only here
 * would leave every iPhone unable to open its data. [ALL] ends with those, so everything on Android that brings a file
 * up to date (the app's database, a restore, the tests) gets both.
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
   * Version 3: reminder cards, Start sessions and Save my spot. Sessions (activation_sessions) and saved spots
   * (handoffs) sync, as on the PC. reminder_cards and after_this are this phone's own short-lived state and never
   * sync. Reminders gain came_back and due_on, for a card that was swiped away and comes back once.
   */
  val CARDS_AND_SESSIONS =
    object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        val reminders = columnsOf(db, "reminders")
        if ("came_back" !in reminders) db.execSQL("ALTER TABLE `reminders` ADD COLUMN `came_back` INTEGER NOT NULL DEFAULT 0")
        if ("due_on" !in reminders) db.execSQL("ALTER TABLE `reminders` ADD COLUMN `due_on` TEXT")
        listOf(
            "CREATE TABLE IF NOT EXISTS `activation_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER, " +
              "`task_title` TEXT NOT NULL, `action` TEXT NOT NULL, `status` TEXT NOT NULL, `started_at` TEXT NOT NULL, `begun_at` TEXT, " +
              "`ended_at` TEXT, `stopping_note` TEXT, `resource` TEXT, `method` TEXT NOT NULL, `step_id` INTEGER, `queue` TEXT NOT NULL, " +
              "`prompt_at` TEXT, `prompt_kind` TEXT, `smaller_count` INTEGER NOT NULL, `touched_at` TEXT, `went_stale` INTEGER NOT NULL, " +
              "`uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_activation_sessions_uid` ON `activation_sessions` (`uid`)",
            "CREATE INDEX IF NOT EXISTS `index_activation_sessions_item_id` ON `activation_sessions` (`item_id`)",
            "CREATE INDEX IF NOT EXISTS `index_activation_sessions_status` ON `activation_sessions` (`status`)",
            "CREATE TABLE IF NOT EXISTS `handoffs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `project` TEXT NOT NULL, `stopped` TEXT, " +
              "`next` TEXT, `links` TEXT NOT NULL, `thoughts` TEXT NOT NULL, `created_at` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', " +
              "`changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_handoffs_uid` ON `handoffs` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `reminder_cards` (`item_id` INTEGER NOT NULL, `shown_at` TEXT NOT NULL, `startable` INTEGER NOT NULL, " +
              "`held` INTEGER NOT NULL, PRIMARY KEY(`item_id`))",
            "CREATE TABLE IF NOT EXISTS `after_this` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, " +
              "`held_at` TEXT NOT NULL)",
          )
          .forEach(db::execSQL)
      }
    }

  /**
   * Version 4: the Lists page's own lists and their entries, with the PC's columns. Shopping needs no table: its
   * entries are items of kind Shopping.
   */
  val LISTS =
    object : Migration(3, 4) {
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

  /**
   * Version 5: To do's filters, as on the PC: the todo_filters table, and items.filter_id for the filter an item is
   * filed under. It checks before adding the column, so it can be renumbered.
   */
  val TODO_FILTERS =
    object : Migration(4, 5) {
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

  /** Version 6: notes and their folders, kept as the PC keeps them, ready for sync. */
  val NOTES =
    object : Migration(5, 6) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, " +
            "`body` TEXT NOT NULL, `folder_id` INTEGER, `created_at` TEXT NOT NULL, `edited_at` TEXT, " +
            "`uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_folder_id` ON `notes` (`folder_id`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_notes_uid` ON `notes` (`uid`)")
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `note_folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
            "`parent_id` INTEGER, `position` INTEGER NOT NULL, `created_at` TEXT NOT NULL, " +
            "`uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_folders_parent_id` ON `note_folders` (`parent_id`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_note_folders_uid` ON `note_folders` (`uid`)")
      }
    }


  /**
   * Version 7: sync's bookkeeping, the same four tables as the PC's (docs/design/sync-design.md 1.5). They stay empty until
   * the phone is paired, so nothing changes for a phone that never syncs.
   */
  val SYNC_BOOKKEEPING =
    object : Migration(6, 7) {
      override fun migrate(db: SupportSQLiteDatabase) {
        listOf(
            "CREATE TABLE IF NOT EXISTS `sync_clock` (`id` INTEGER NOT NULL, `device` TEXT NOT NULL, `wall` INTEGER NOT NULL, " +
              "`counter` INTEGER NOT NULL, `seq` INTEGER NOT NULL, `applying` INTEGER NOT NULL DEFAULT 0, `epoch` TEXT NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `sync_rows` (`table_name` TEXT NOT NULL, `uid` TEXT NOT NULL, `born` TEXT NOT NULL, `hlc` TEXT NOT NULL, " +
              "`gone` TEXT, `seq` INTEGER NOT NULL, `via` TEXT, PRIMARY KEY(`table_name`, `uid`))",
            "CREATE INDEX IF NOT EXISTS `sync_rows_seq` ON `sync_rows` (`seq`)",
            "CREATE TABLE IF NOT EXISTS `sync_fields` (`table_name` TEXT NOT NULL, `uid` TEXT NOT NULL, `grp` TEXT NOT NULL, `stamp` TEXT NOT NULL, " +
              "`base` TEXT, `held` TEXT, PRIMARY KEY(`table_name`, `uid`, `grp`))",
            "CREATE TABLE IF NOT EXISTS `sync_held` (`table_name` TEXT NOT NULL, `uid` TEXT NOT NULL, `record` TEXT NOT NULL, " +
              "`waiting_for` TEXT, PRIMARY KEY(`table_name`, `uid`))",
          )
          .forEach(db::execSQL)
      }
    }

  /**
   * Version 8: doses, Waiting on and "This didn't help", as the PC keeps them. items gains dose; dose_taken keeps each
   * Took it, waiting_on the wait beside an item, and feedback each click. All of them sync.
   */
  val DOSES_WAITING_FEEDBACK =
    object : Migration(7, 8) {
      override fun migrate(db: SupportSQLiteDatabase) {
        if ("dose" !in columnsOf(db, "items")) db.execSQL("ALTER TABLE `items` ADD COLUMN `dose` INTEGER NOT NULL DEFAULT 0")
        listOf(
            "CREATE TABLE IF NOT EXISTS `dose_taken` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, " +
              "`due_on` TEXT NOT NULL, `taken_at` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_dose_taken_item_id_due_on` ON `dose_taken` (`item_id`, `due_on`)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_dose_taken_uid` ON `dose_taken` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `waiting_on` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, " +
              "`who` TEXT NOT NULL, `topic` TEXT, `since` TEXT NOT NULL, `follow_up_on` TEXT NOT NULL, `email` TEXT, `replied_at` TEXT, " +
              "`reply_from` TEXT, `reply_subject` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_waiting_on_item_id` ON `waiting_on` (`item_id`)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_waiting_on_uid` ON `waiting_on` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `feedback` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `at` TEXT NOT NULL, `feature` TEXT NOT NULL, " +
              "`item_id` INTEGER, `item_title` TEXT, `note` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_feedback_uid` ON `feedback` (`uid`)",
          )
          .forEach(db::execSQL)
      }
    }

  /**
   * Version 9: work hours, one-off shifts and days off, tonight's check-offs, and the settings that sync with the PC
   * (bedtime choices, working from home, hourly pay), with the PC's columns. All four sync.
   */
  val EVENING =
    object : Migration(8, 9) {
      override fun migrate(db: SupportSQLiteDatabase) = io.github.dl4p1n.waypoint.data.evening.EveningTables.create(db)
    }

  /** Version 10: how startable reminders were answered (reminder_answers), which the suggestion on To do learns from. */
  val REMINDER_ANSWERS =
    object : Migration(9, 10) {
      override fun migrate(db: SupportSQLiteDatabase) {
        listOf(
            "CREATE TABLE IF NOT EXISTS `reminder_answers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `answered_at` TEXT NOT NULL, " +
              "`item_id` INTEGER, `answer` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_reminder_answers_uid` ON `reminder_answers` (`uid`)",
            "CREATE INDEX IF NOT EXISTS `index_reminder_answers_item_id` ON `reminder_answers` (`item_id`)",
          )
          .forEach(db::execSQL)
      }
    }

  /**
   * Version 11: calendar links and the regular schedule (docs/design/general-calendar-plan.md 4.2 and 4.6). calendars and
   * regular_schedule sync; calendar_reads (how each read went) and calendar_occurrences (what was read) stay on the
   * phone. The links themselves are never in the database.
   */
  val CALENDARS =
    object : Migration(10, 11) {
      override fun migrate(db: SupportSQLiteDatabase) {
        listOf(
            "CREATE TABLE IF NOT EXISTS `calendars` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `host` TEXT NOT NULL DEFAULT '', " +
              "`usually` TEXT, `travel_minutes` INTEGER NOT NULL DEFAULT 0, `reminders` INTEGER NOT NULL DEFAULT 1, `leave_alerts` INTEGER NOT NULL DEFAULT 0, " +
              "`position` INTEGER NOT NULL DEFAULT 0, `added_at` TEXT NOT NULL, `removed_at` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_calendars_uid` ON `calendars` (`uid`)",
            "CREATE TABLE IF NOT EXISTS `calendar_reads` (`calendar_id` INTEGER NOT NULL, `etag` TEXT, `last_modified` TEXT, `body_hash` TEXT, `checked_at` TEXT, " +
              "`content_changed_at` TEXT, `last_error` TEXT, `failures` INTEGER NOT NULL DEFAULT 0, `next_try_at` TEXT, `found` INTEGER NOT NULL DEFAULT 0, " +
              "`partial` INTEGER NOT NULL DEFAULT 0, `tried_at` TEXT, PRIMARY KEY(`calendar_id`))",
            "CREATE TABLE IF NOT EXISTS `calendar_occurrences` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `calendar_id` INTEGER NOT NULL, `event_uid` TEXT NOT NULL, " +
              "`occurrence` TEXT NOT NULL, `title` TEXT NOT NULL, `grp` TEXT, `all_day` INTEGER NOT NULL, `start_at` TEXT, `end_at` TEXT, `date` TEXT NOT NULL, " +
              "`end_date` TEXT, `location` TEXT, `repeats` INTEGER NOT NULL DEFAULT 0, `type` TEXT NOT NULL, `guess` TEXT NOT NULL, `confidence` INTEGER NOT NULL DEFAULT 0, " +
              "`type_source` TEXT NOT NULL, `done` INTEGER NOT NULL DEFAULT 0, `done_at` TEXT)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_calendar_occurrences_calendar_id_event_uid_occurrence` ON `calendar_occurrences` (`calendar_id`, `event_uid`, `occurrence`)",
            "CREATE INDEX IF NOT EXISTS `index_calendar_occurrences_date` ON `calendar_occurrences` (`date`)",
            "CREATE TABLE IF NOT EXISTS `regular_schedule` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `place` TEXT, " +
              "`days` TEXT NOT NULL, `start_time` TEXT NOT NULL, `end_time` TEXT NOT NULL, `travel_minutes` INTEGER NOT NULL DEFAULT 0, `leave_alerts` INTEGER NOT NULL DEFAULT 1, " +
              "`plan_night` INTEGER NOT NULL DEFAULT 1, `starts_on` TEXT, `ends_on` TEXT, `skip_dates` TEXT, `position` INTEGER NOT NULL DEFAULT 0, `added_at` TEXT NOT NULL, " +
              "`removed_at` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_regular_schedule_uid` ON `regular_schedule` (`uid`)",
          )
          .forEach(db::execSQL)
      }
    }

  /** Version 12: the budget's tables (sync phase 3). Self-contained, so the merge can renumber it. */
  val BUDGET =
    object : Migration(11, 12) {
      override fun migrate(db: SupportSQLiteDatabase) = io.github.dl4p1n.waypoint.budget.BudgetTables.create(db::execSQL)
    }

  /**
   * Version 13: corrections to calendar event types (calendar_type_rules), which sync, and on each stored occurrence
   * whether a correction hides it and which typed item it is the same as (plan 2.5 and 3.4). Self-contained, so the
   * merge can renumber it.
   */
  val CALENDAR_CORRECTIONS =
    object : Migration(12, 13) {
      override fun migrate(db: SupportSQLiteDatabase) {
        listOf(
            "CREATE TABLE IF NOT EXISTS `calendar_type_rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `calendar_id` INTEGER NOT NULL, " +
              "`scope` TEXT NOT NULL, `key` TEXT NOT NULL, `type` TEXT, `hidden` INTEGER NOT NULL DEFAULT 0, `remind_before` INTEGER, `title` TEXT, " +
              "`created_at` TEXT NOT NULL, `removed_at` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_calendar_type_rules_uid` ON `calendar_type_rules` (`uid`)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_calendar_type_rules_calendar_id_scope_key` ON `calendar_type_rules` (`calendar_id`, `scope`, `key`)",
          )
          .forEach(db::execSQL)
        val occurrences = columnsOf(db, "calendar_occurrences")
        if ("hidden" !in occurrences) db.execSQL("ALTER TABLE `calendar_occurrences` ADD COLUMN `hidden` INTEGER NOT NULL DEFAULT 0")
        if ("matched_item_id" !in occurrences) db.execSQL("ALTER TABLE `calendar_occurrences` ADD COLUMN `matched_item_id` INTEGER")
        if ("match_source" !in occurrences) db.execSQL("ALTER TABLE `calendar_occurrences` ADD COLUMN `match_source` TEXT")
      }
    }

  /**
   * Version 14: payment app money and what it was (repayments, repayment_shares), so the question and its answer sync.
   * Self-contained, so the merge can renumber it.
   */
  val PAYMENT_APP_MONEY =
    object : Migration(13, 14) {
      override fun migrate(db: SupportSQLiteDatabase) = io.github.dl4p1n.waypoint.budget.PaymentAppTables.create(db::execSQL)
    }

  /**
   * Version 15: on each stored occurrence whether its typed item keeps its own date (item_stays), set by Undo after
   * the item followed the event to a new date (plan 2.5). Local only. Self-contained, so the merge can renumber it.
   */
  val CALENDAR_ITEM_STAYS =
    object : Migration(14, 15) {
      override fun migrate(db: SupportSQLiteDatabase) {
        if ("item_stays" !in columnsOf(db, "calendar_occurrences")) db.execSQL("ALTER TABLE `calendar_occurrences` ADD COLUMN `item_stays` INTEGER NOT NULL DEFAULT 0")
      }
    }

  /**
   * Version 16: each payment app payment remembers the other read of the same money it took (also_key), so a second
   * like payment is never taken as it. It syncs, in the key group. Self-contained, so the merge can renumber it.
   */
  val PAYMENT_APP_ALSO_KEY =
    object : Migration(15, 16) {
      override fun migrate(db: SupportSQLiteDatabase) {
        if ("also_key" !in columnsOf(db, "repayments")) db.execSQL("ALTER TABLE `repayments` ADD COLUMN `also_key` TEXT")
      }
    }

  val ALL: Array<Migration> =
    arrayOf(
      SYNC_READY, CARDS_AND_SESSIONS, LISTS, TODO_FILTERS, NOTES, SYNC_BOOKKEEPING, DOSES_WAITING_FEEDBACK, EVENING, REMINDER_ANSWERS, CALENDARS, BUDGET,
      CALENDAR_CORRECTIONS, PAYMENT_APP_MONEY, CALENDAR_ITEM_STAYS, PAYMENT_APP_ALSO_KEY,
    ) + SharedMigrations.ALL

  /** A table's column names. */
  fun columnsOf(db: SupportSQLiteDatabase, table: String): Set<String> =
    db.query("PRAGMA table_info(`$table`)").use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) } }

  /**
   * Adds uid and changed_at to a table that has rows already, giving each row its own new uid. Use it in the
   * migration that brings an older table into sync; a new table gets both columns in its CREATE TABLE.
   */
  fun addSyncColumns(db: SupportSQLiteDatabase, table: String) {
    val columns = columnsOf(db, table)
    if ("uid" !in columns) db.execSQL("ALTER TABLE `$table` ADD COLUMN `uid` TEXT NOT NULL DEFAULT ''")
    if ("changed_at" !in columns) db.execSQL("ALTER TABLE `$table` ADD COLUMN `changed_at` TEXT NOT NULL DEFAULT ''")
    db.execSQL("UPDATE `$table` SET uid = ${Sync.NEW_UID_SQL} WHERE uid = ''")
    db.execSQL("UPDATE `$table` SET changed_at = ${Sync.NOW_SQL} WHERE changed_at = ''")
    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_${table}_uid` ON `$table` (`uid`)")
  }
}
