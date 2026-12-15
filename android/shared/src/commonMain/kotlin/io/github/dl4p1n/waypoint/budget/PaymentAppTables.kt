package io.github.dl4p1n.waypoint.budget

/**
 * The payment app money tables' migration (repayments and repayment_shares), on its own so it can be renumbered.
 * Every statement can run again harmlessly, so it can come from either version before it. Room's own SQL for these
 * entities, from its exported schema.
 */
object PaymentAppTables {
  val SQL: List<String> =
    listOf(
      "CREATE TABLE IF NOT EXISTS `repayments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `import_key` TEXT NOT NULL, `payer` TEXT NOT NULL, `cents` INTEGER NOT NULL, `note` TEXT, `received_on` TEXT NOT NULL, `status` TEXT NOT NULL DEFAULT 'pending', `rest` TEXT, `answer_id` TEXT, `same_money` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_repayments_uid` ON `repayments` (`uid`)",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_repayments_import_key` ON `repayments` (`import_key`)",
      "CREATE TABLE IF NOT EXISTS `repayment_shares` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `repayment_key` TEXT NOT NULL, `item_uid` TEXT, `cents` INTEGER NOT NULL, `answer_id` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_repayment_shares_uid` ON `repayment_shares` (`uid`)",
      "CREATE INDEX IF NOT EXISTS `index_repayment_shares_repayment_key` ON `repayment_shares` (`repayment_key`)",
    )

  /** Runs each statement through [execSQL]: a SupportSQLiteDatabase's on Android, a SQLiteConnection's on the iPhone. */
  fun create(execSQL: (String) -> Unit) = SQL.forEach(execSQL)
}
