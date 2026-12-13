package io.github.dl4p1n.waypoint.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Builds the database as it was at an old version, from the exported schemas in shared/schemas, so a migration can be
 * tried on real rows. In a test:
 *
 * ```
 * @get:Rule val migrations = MigrationTesting.helper()
 *
 * val db = MigrationTesting.upgrade(migrations, from = 2) { old -> old.execSQL("INSERT INTO ...") }
 * ```
 *
 * upgrade runs every migration up to WaypointDatabase.VERSION and checks the result matches what Room expects.
 */
object MigrationTesting {
  const val NAME = "migration-test.db"

  fun helper(): MigrationTestHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), WaypointDatabase::class.java)

  fun upgrade(helper: MigrationTestHelper, from: Int, seed: (SupportSQLiteDatabase) -> Unit = {}): SupportSQLiteDatabase {
    helper.createDatabase(NAME, from).apply {
      seed(this)
      close()
    }
    return helper.runMigrationsAndValidate(NAME, WaypointDatabase.VERSION, true, *Migrations.ALL)
  }

  /** Every row of a query, as column name to text, for checking what a migration left. */
  fun rows(db: SupportSQLiteDatabase, sql: String): List<Map<String, String?>> =
    db.query(sql).use { cursor ->
      buildList {
        while (cursor.moveToNext()) add((0 until cursor.columnCount).associate { cursor.getColumnName(it) to cursor.getString(it) })
      }
    }
}
