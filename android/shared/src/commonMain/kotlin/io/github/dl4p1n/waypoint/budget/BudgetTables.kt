package io.github.dl4p1n.waypoint.budget

/**
 * The budget tables' migration, on its own so it can be renumbered. Generated from Room's schema for these entities.
 * A database made new (as the iPhone's is) gets these tables from Room itself; this is for one that predates them.
 */
object BudgetTables {
  val SQL: List<String> =
    listOf(
      "CREATE TABLE IF NOT EXISTS `expenses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `due_date` TEXT, `amount_cents` INTEGER, `category` TEXT, `one_off` INTEGER NOT NULL, `reimbursed_cents` INTEGER NOT NULL, `import_key` TEXT, `account` TEXT, `created_at` TEXT NOT NULL, `canceled` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_expenses_uid` ON `expenses` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `budget_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `monthly_cents` INTEGER, `period` TEXT NOT NULL, `position` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_budget_categories_uid` ON `budget_categories` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `budget_accounts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `kind` TEXT NOT NULL, `balance_cents` INTEGER NOT NULL, `updated_on` TEXT NOT NULL, `limit_cents` INTEGER, `close_day` INTEGER, `autopay_day` INTEGER, `alert_cents` INTEGER, `set_at` TEXT, `position` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_budget_accounts_uid` ON `budget_accounts` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `merchant_rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `match` TEXT NOT NULL, `category` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_merchant_rules_uid` ON `merchant_rules` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `wait_list` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `description` TEXT NOT NULL, `price_cents` INTEGER NOT NULL, `added_at` TEXT NOT NULL, `hours` INTEGER NOT NULL, `reason` TEXT, `decision` TEXT, `checked_in` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_wait_list_uid` ON `wait_list` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `other_income` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `received_on` TEXT NOT NULL, `source` TEXT NOT NULL, `amount_cents` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_other_income_uid` ON `other_income` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `checking_activity` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `import_key` TEXT NOT NULL, `posted_on` TEXT NOT NULL, `description` TEXT NOT NULL, `cents` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_checking_activity_uid` ON `checking_activity` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `card_payments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `import_key` TEXT NOT NULL, `account` TEXT NOT NULL, `paid_on` TEXT NOT NULL, `cents` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_card_payments_uid` ON `card_payments` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `budget_schedule` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `label` TEXT NOT NULL, `amount_cents` INTEGER NOT NULL, `days` TEXT NOT NULL, `earlier_on_weekend` INTEGER NOT NULL, `pattern` TEXT NOT NULL, `anchor` TEXT, `account` TEXT, `added_on` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_budget_schedule_uid` ON `budget_schedule` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `pay_calendar` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `schedule_id` INTEGER, `pay_on` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_pay_calendar_uid` ON `pay_calendar` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `pay_deposits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `label` TEXT NOT NULL, `due_on` TEXT NOT NULL, `received_on` TEXT NOT NULL, `cents` INTEGER NOT NULL, `typed_key` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_pay_deposits_uid` ON `pay_deposits` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `credit_scores` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `on_date` TEXT NOT NULL, `score` INTEGER NOT NULL, `source` TEXT, `note` TEXT, `added_at` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_credit_scores_uid` ON `credit_scores` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `net_worth_snapshots` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `day` TEXT NOT NULL, `assets_cents` INTEGER NOT NULL, `owed_cents` INTEGER NOT NULL, `parts` TEXT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_net_worth_snapshots_uid` ON `net_worth_snapshots` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `brokerage_deposits` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `received_on` TEXT NOT NULL, `cents` INTEGER NOT NULL, `message_id` TEXT, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_brokerage_deposits_uid` ON `brokerage_deposits` (`uid`)",
      "CREATE TABLE IF NOT EXISTS `import_matches` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `import_key` TEXT NOT NULL, `item_uid` TEXT, `typed` INTEGER NOT NULL, `backfilled` INTEGER NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `changed_at` TEXT NOT NULL DEFAULT '')",
      "CREATE UNIQUE INDEX IF NOT EXISTS `index_import_matches_uid` ON `import_matches` (`uid`)",
    )

  /** Runs each statement through [execSQL]: a SupportSQLiteDatabase's on Android, a SQLiteConnection's on the iPhone. */
  fun create(execSQL: (String) -> Unit) = SQL.forEach(execSQL)
}
