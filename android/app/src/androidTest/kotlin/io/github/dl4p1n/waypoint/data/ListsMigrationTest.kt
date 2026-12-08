package io.github.dl4p1n.waypoint.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListsMigrationTest {
  @get:Rule val migrations = MigrationTesting.helper()

  @Test
  fun the_lists_migration_adds_empty_lists_and_keeps_every_item() {
    val db =
      MigrationTesting.upgrade(migrations, from = 3) { old ->
        old.execSQL(
          "INSERT INTO items (id, kind, title, done, canceled, uid, changed_at) " +
            "VALUES (1, 'Task', 'Made up errand', 0, 0, 'a1b2c3d4-0000-4000-8000-000000000001', '2026-11-02T10:00:00.000Z')"
        )
      }

    assertEquals(listOf("Made up errand"), MigrationTesting.rows(db, "SELECT title FROM items").map { it["title"] })
    assertEquals(0, MigrationTesting.rows(db, "SELECT * FROM lists").size)
    assertEquals(0, MigrationTesting.rows(db, "SELECT * FROM list_entries").size)
    db.close()
  }
}
