package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Keeps every table of the user's data ready to sync later with the PC, without syncing anything now:
 * - Each row has a `uid`, a random UUID made when the row is made and never changed, so the same row can be found on
 *   another device. The local Long `id` stays for Room's own links between rows.
 * - Each row has `changed_at`, the UTC moment it last changed ("2026-12-08T14:05:09.120Z").
 * - Deleting a row leaves a [TombstoneEntity] behind, so the deletion can be passed on.
 *
 * The database keeps all three by itself with triggers, so a DAO never has to remember them. An entity leaves
 * `uid` and `changedAt` empty (""): an insert then gets a new uid and the time, and an update keeps the uid and
 * stamps the time. A uid that's already set can't be changed to another. To add a table, give its entity the two
 * columns (see ItemEntity), a unique index on uid, and add its name to [TABLES].
 */
object Sync {
  /** Every table of the user's data. Each one gets the triggers below when the database opens. */
  val TABLES: List<String> = listOf("items", "reminders", "item_history", "activation_sessions", "handoffs", "lists", "list_entries", "todo_filters", "notes", "note_folders", "dose_taken", "waiting_on", "feedback", "work_hours", "work_dates", "bedtime_marks", "preferences", "reminder_answers", "calendars", "calendar_type_rules", "regular_schedule", "expenses", "budget_categories", "budget_accounts", "merchant_rules", "wait_list", "other_income", "checking_activity", "card_payments", "budget_schedule", "pay_calendar", "pay_deposits", "credit_scores", "net_worth_snapshots", "brokerage_deposits", "import_matches", "repayments", "repayment_shares")

  /**
   * Tables that stay on this phone and never sync: what a reminder card showing now, or an item held for "after
   * this", is about this phone only and lasts a day at most. How reading each calendar link went (calendar_reads) and
   * the occurrences read from it (calendar_occurrences) are rebuilt from the link on every read, and each device reads
   * its own links, so they stay here too. They need no uid, changed_at or tombstones.
   */
  val LOCAL_ONLY: List<String> = listOf("reminder_cards", "after_this", "calendar_reads", "calendar_occurrences")

  /** Sync's own bookkeeping (docs/design/sync-design.md 1.5), empty until the phone is paired. Never the user's data. */
  val BOOKKEEPING: List<String> = listOf("sync_clock", "sync_rows", "sync_fields", "sync_held")

  /** A uid made in Kotlin, for code that needs to know a new row's uid before it's saved: a random version 4 UUID. */
  @OptIn(ExperimentalUuidApi::class) fun newUid(): String = Uuid.random().toString()

  /** Now, in UTC, as SQLite writes it: "2026-12-08T14:05:09.120Z". The same all through one statement. */
  const val NOW_SQL = "strftime('%Y-%m-%dT%H:%M:%fZ', 'now')"

  /** A random version 4 UUID, made in SQL. */
  const val NEW_UID_SQL =
    "lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-' || " +
      "substr('89ab', 1 + (abs(random()) % 4), 1) || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6)))"

  /**
   * Puts each table's triggers in place, fresh each time the database opens, so a new table or a changed trigger is
   * always current. Room turns on recursive triggers, so each trigger's own UPDATE is written to stop at once: it
   * changes nothing the second time round. Rows are found by rowid, which every Room table has. [execSQL] runs one
   * statement on the open database: on Android a SupportSQLiteDatabase's, on the iPhone a SQLiteConnection's.
   */
  fun installTriggers(execSQL: (String) -> Unit, tables: List<String> = TABLES) {
    for (table in tables) {
      for (name in listOf("new_uid", "insert", "keep_uid", "fixed_uid", "stamp", "delete")) execSQL("DROP TRIGGER IF EXISTS sync_${table}_$name")
      execSQL(
        """
        CREATE TRIGGER sync_${table}_new_uid AFTER INSERT ON `$table` WHEN NEW.uid = ''
        BEGIN UPDATE `$table` SET uid = $NEW_UID_SQL WHERE rowid = NEW.rowid AND uid = ''; END
        """
      )
      // A row made again with a deleted row's uid (an Undo, say) is no longer deleted.
      execSQL(
        """
        CREATE TRIGGER sync_${table}_insert AFTER INSERT ON `$table`
        BEGIN
          DELETE FROM tombstones WHERE table_name = '$table' AND uid = NEW.uid AND NEW.uid <> '';
          UPDATE `$table` SET changed_at = $NOW_SQL WHERE rowid = NEW.rowid AND changed_at = '';
        END
        """
      )
      execSQL(
        """
        CREATE TRIGGER sync_${table}_keep_uid AFTER UPDATE ON `$table` WHEN NEW.uid = '' AND OLD.uid <> ''
        BEGIN UPDATE `$table` SET uid = OLD.uid WHERE rowid = NEW.rowid; END
        """
      )
      execSQL(
        """
        CREATE TRIGGER sync_${table}_fixed_uid BEFORE UPDATE ON `$table`
        WHEN OLD.uid <> '' AND NEW.uid <> '' AND NEW.uid <> OLD.uid
        BEGIN SELECT RAISE(ABORT, 'A row''s uid never changes'); END
        """
      )
      // An update that brings its own new changed_at (as sync will) keeps it. Anything else is stamped now.
      execSQL(
        """
        CREATE TRIGGER sync_${table}_stamp AFTER UPDATE ON `$table` WHEN NEW.changed_at = OLD.changed_at OR NEW.changed_at = ''
        BEGIN UPDATE `$table` SET changed_at = $NOW_SQL WHERE rowid = NEW.rowid AND changed_at <> $NOW_SQL; END
        """
      )
      execSQL(
        """
        CREATE TRIGGER sync_${table}_delete AFTER DELETE ON `$table`
        BEGIN INSERT INTO tombstones (table_name, uid, deleted_at) VALUES ('$table', OLD.uid, $NOW_SQL); END
        """
      )
    }
  }
}

/** A row that will sync: its lasting [uid], and when it last [changedAt], in UTC. */
interface Synced {
  val uid: String
  val changedAt: String
}

/** What's left of a deleted row: which table, its uid, and when, in UTC. The triggers write these, never a DAO. */
@Entity(tableName = "tombstones", indices = [Index(value = ["table_name", "uid"])])
data class TombstoneEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "table_name") val tableName: String,
  val uid: String,
  @ColumnInfo(name = "deleted_at") val deletedAt: String,
)

@Dao
interface TombstoneDao {
  @Query("SELECT * FROM tombstones WHERE table_name = :table ORDER BY id") suspend fun forTable(table: String): List<TombstoneEntity>
}
