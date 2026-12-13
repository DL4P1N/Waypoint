package io.github.dl4p1n.waypoint.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MigrationTest {
  @get:Rule val migrations = MigrationTesting.helper()

  private val uuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
  private val utc = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$""")

  @Test
  fun every_version_upgrades_to_the_latest() {
    val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
    val exported = context.assets.list(WaypointDatabase::class.java.canonicalName!!).orEmpty().toSet()
    for (version in 1 until WaypointDatabase.VERSION) {
      // A version with no exported schema here is covered by its own migration test.
      if ("$version.json" !in exported) continue
      migrations.createDatabase("from-$version.db", version).close()
      migrations.runMigrationsAndValidate("from-$version.db", WaypointDatabase.VERSION, true, *Migrations.ALL).close()
    }
  }

  @Test
  fun version_14_adds_payment_app_money_through_13_and_keeps_purchases() {
    migrations.createDatabase("payments.db", 12).apply {
      execSQL("INSERT INTO expenses (title, amount_cents, one_off, reimbursed_cents, created_at, canceled) VALUES ('Made up diner', 3000, 0, 0, '2026-12-07T12:00:00', 0)")
      close()
    }
    val db = migrations.runMigrationsAndValidate("payments.db", WaypointDatabase.VERSION, true, *Migrations.ALL)
    db.execSQL("INSERT INTO repayments (import_key, payer, cents, received_on) VALUES ('app|1', 'Alex Rivera', 4000, '2026-12-07')")
    db.query("SELECT status FROM repayments").use { it.moveToFirst(); assertEquals("pending", it.getString(0)) }
    db.query("SELECT COUNT(*) FROM expenses").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
    // Run again: nothing changes and nothing fails.
    Migrations.PAYMENT_APP_MONEY.migrate(db)
    db.query("SELECT COUNT(*) FROM repayments").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
    db.close()
  }

  @Test
  fun version_16_lets_a_payment_remember_its_other_read_and_keeps_payments() {
    migrations.createDatabase("also.db", 15).apply {
      execSQL("INSERT INTO repayments (import_key, payer, cents, received_on, uid) VALUES ('teller|made-up-1', 'Tailspin Pay', 3000, '2026-12-08', 'u1')")
      close()
    }
    val db = migrations.runMigrationsAndValidate("also.db", WaypointDatabase.VERSION, true, *Migrations.ALL)
    db.query("SELECT also_key FROM repayments").use { it.moveToFirst(); assertTrue(it.isNull(0)) }
    // Run again: nothing changes and nothing fails.
    Migrations.PAYMENT_APP_ALSO_KEY.migrate(db)
    db.query("SELECT COUNT(*) FROM repayments").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
    db.close()
  }

  @Test
  fun version_2_gives_every_existing_row_its_own_uid_and_a_change_time() {
    val db =
      MigrationTesting.upgrade(migrations, from = 1) { old ->
        old.execSQL("INSERT INTO items (id, kind, title, done, canceled) VALUES (1, 'Task', 'Made up errand', 0, 0)")
        old.execSQL("INSERT INTO items (id, kind, title, done, canceled) VALUES (2, 'Task', 'Made up chore', 1, 0)")
        old.execSQL("INSERT INTO reminders (id, item_id, remind_at, follow_up) VALUES (1, 1, '2026-11-02T09:00:00', 0)")
        old.execSQL(
          "INSERT INTO item_history (id, happened_at, action, item_id, kind, title, hidden) " +
            "VALUES (1, '2026-11-02T10:00:00', 'Done', 2, 'Task', 'Made up chore', 0)"
        )
      }

    for (table in listOf("items", "reminders", "item_history")) {
      val rows = MigrationTesting.rows(db, "SELECT uid, changed_at FROM $table")
      assertTrue(table, rows.isNotEmpty())
      rows.forEach { row ->
        assertTrue("$table uid ${row["uid"]}", uuid.matches(row["uid"]!!))
        assertTrue("$table changed_at ${row["changed_at"]}", utc.matches(row["changed_at"]!!))
      }
      assertEquals(table, rows.size, rows.map { it["uid"] }.toSet().size)
    }
    assertEquals(listOf("Made up errand", "Made up chore"), MigrationTesting.rows(db, "SELECT title FROM items ORDER BY id").map { it["title"] })
    assertEquals(0, MigrationTesting.rows(db, "SELECT * FROM tombstones").size)
    db.close()
  }

  @Test
  fun version_3_from_1_adds_cards_and_sessions_and_keeps_reminders() {
    val db =
      MigrationTesting.upgrade(migrations, from = 1) { old ->
        old.execSQL("INSERT INTO items (id, kind, title, due_date, done, canceled) VALUES (1, 'Task', 'Made up task', '2026-11-02', 0, 0)")
        old.execSQL("INSERT INTO reminders (id, item_id, remind_at, follow_up) VALUES (1, 1, '2026-11-02T09:00:00', 1)")
      }

    val reminder = MigrationTesting.rows(db, "SELECT follow_up, came_back, due_on, uid FROM reminders").single()
    assertEquals("1", reminder["follow_up"])
    assertEquals("0", reminder["came_back"])
    assertEquals(null, reminder["due_on"])
    assertTrue(uuid.matches(reminder["uid"]!!))
    for (table in listOf("activation_sessions", "handoffs", "reminder_cards", "after_this")) {
      assertEquals(table, 0, MigrationTesting.rows(db, "SELECT * FROM $table").size)
    }
    db.close()
  }

  @Test
  fun version_3_from_2_keeps_rows_and_their_uids() {
    val uid = "0b7d1c2e-1111-4222-8333-444455556666"
    val db =
      MigrationTesting.upgrade(migrations, from = 2) { old ->
        old.execSQL(
          "INSERT INTO items (id, kind, title, done, canceled, uid, changed_at) " +
            "VALUES (1, 'Task', 'Made up errand', 0, 0, 'a7d1c2e0-1111-4222-8333-444455556666', '2026-11-02T09:00:00.000Z')"
        )
        old.execSQL(
          "INSERT INTO reminders (id, item_id, remind_at, follow_up, uid, changed_at) " +
            "VALUES (1, 1, '2026-11-02T09:00:00', 0, '$uid', '2026-11-02T09:00:00.000Z')"
        )
      }

    val reminder = MigrationTesting.rows(db, "SELECT uid, changed_at, came_back, due_on FROM reminders").single()
    assertEquals(uid, reminder["uid"])
    assertEquals("2026-11-02T09:00:00.000Z", reminder["changed_at"])
    assertEquals("0", reminder["came_back"])
    assertEquals(null, reminder["due_on"])
    assertEquals(listOf("Made up errand"), MigrationTesting.rows(db, "SELECT title FROM items").map { it["title"] })
    db.close()
  }

  @Test
  fun version_6_adds_notes_and_folders_ready_for_sync_and_keeps_items() {
    val db = MigrationTesting.upgrade(migrations, from = 5) { old ->
      old.execSQL("INSERT INTO items (id, kind, title, done, canceled, uid, changed_at) VALUES (1, 'Task', 'Made up errand', 0, 0, 'u1', 't1')")
    }
    // The app puts the sync triggers in place each time it opens the database.
    Sync.installTriggers(db)
    db.execSQL("INSERT INTO note_folders (name, position, created_at) VALUES ('Made up class', 0, '2026-12-08T09:00:00')")
    db.execSQL("INSERT INTO notes (title, body, folder_id, created_at) VALUES ('Made up note', 'Line one', 1, '2026-12-08T09:00:00')")
    for (table in listOf("notes", "note_folders")) {
      val row = MigrationTesting.rows(db, "SELECT uid, changed_at FROM $table").single()
      assertTrue("$table uid ${row["uid"]}", uuid.matches(row["uid"]!!))
      assertTrue("$table changed_at ${row["changed_at"]}", utc.matches(row["changed_at"]!!))
    }
    assertEquals(listOf("Made up errand"), MigrationTesting.rows(db, "SELECT title FROM items").map { it["title"] })
    db.close()
  }

  @Test
  fun version_8_adds_doses_waits_and_feedback_ready_for_sync_and_keeps_items() {
    val db = MigrationTesting.upgrade(migrations, from = 7) { old ->
      old.execSQL("INSERT INTO items (id, kind, title, done, canceled, uid, changed_at) VALUES (1, 'Reminder', 'Made up vitamin', 0, 0, 'u1', 't1')")
    }
    Sync.installTriggers(db)
    assertEquals(listOf("0"), MigrationTesting.rows(db, "SELECT dose FROM items").map { it["dose"] })
    db.execSQL("INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES (1, '2026-12-08', '2026-12-08T08:12:00')")
    db.execSQL("INSERT INTO waiting_on (item_id, who, since, follow_up_on) VALUES (1, 'Prof. Ash', '2026-12-08T10:05:00', '2026-12-11')")
    db.execSQL("INSERT INTO feedback (at, feature, item_id, item_title) VALUES ('2026-12-08T10:06:00', 'reminder', 1, 'Made up vitamin')")
    for (table in listOf("dose_taken", "waiting_on", "feedback")) {
      val row = MigrationTesting.rows(db, "SELECT uid, changed_at FROM $table").single()
      assertTrue("$table uid ${row["uid"]}", uuid.matches(row["uid"]!!))
      assertTrue("$table changed_at ${row["changed_at"]}", utc.matches(row["changed_at"]!!))
    }
    assertEquals(listOf("Made up vitamin"), MigrationTesting.rows(db, "SELECT title FROM items").map { it["title"] })
    db.close()
  }

  @Test
  fun version_13_adds_type_rules_ready_for_sync_and_keeps_calendar_occurrences() {
    val db = MigrationTesting.upgrade(migrations, from = 12) { old ->
      old.execSQL("INSERT INTO calendars (id, name, added_at, uid, changed_at) VALUES (1, 'Made-up family', '2026-12-09T09:00:00', 'c1', 't1')")
      old.execSQL(
        "INSERT INTO calendar_occurrences (calendar_id, event_uid, occurrence, title, all_day, date, type, guess, confidence, type_source, done) " +
          "VALUES (1, 'made-up-1', '', 'Made up quiz', 0, '2026-12-11', 'Exam', 'Exam', 80, 'guess', 1)"
      )
    }
    Sync.installTriggers(db)
    val occurrence = MigrationTesting.rows(db, "SELECT title, done, hidden, matched_item_id, match_source FROM calendar_occurrences").single()
    assertEquals(mapOf("title" to "Made up quiz", "done" to "1", "hidden" to "0", "matched_item_id" to null, "match_source" to null), occurrence)
    db.execSQL("INSERT INTO calendar_type_rules (calendar_id, scope, key, type, created_at) VALUES (1, 'series', 'made-up-1', 'Class', '2026-12-09T10:00:00')")
    val rule = MigrationTesting.rows(db, "SELECT hidden, uid, changed_at FROM calendar_type_rules").single()
    assertEquals("0", rule["hidden"])
    assertTrue(uuid.matches(rule["uid"]!!))
    assertTrue(utc.matches(rule["changed_at"]!!))
    db.close()
  }

  @Test
  fun version_15_adds_item_stays_and_keeps_calendar_occurrences() {
    val db = MigrationTesting.upgrade(migrations, from = 14) { old ->
      old.execSQL("INSERT INTO calendars (id, name, added_at, uid, changed_at) VALUES (1, 'Made-up family', '2026-12-09T09:00:00', 'c1', 't1')")
      old.execSQL(
        "INSERT INTO calendar_occurrences (calendar_id, event_uid, occurrence, title, all_day, date, type, guess, confidence, type_source, done, matched_item_id, match_source) " +
          "VALUES (1, 'made-up-1', '', 'Made up quiz', 0, '2026-12-11', 'Exam', 'Exam', 80, 'guess', 0, 7, 'auto')"
      )
    }
    val occurrence = MigrationTesting.rows(db, "SELECT title, matched_item_id, item_stays FROM calendar_occurrences").single()
    assertEquals(mapOf("title" to "Made up quiz", "matched_item_id" to "7", "item_stays" to "0"), occurrence)
    // Run again: nothing changes and nothing fails.
    Migrations.CALENDAR_ITEM_STAYS.migrate(db)
    db.close()
  }
}
