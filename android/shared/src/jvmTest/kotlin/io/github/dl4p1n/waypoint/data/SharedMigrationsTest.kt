package io.github.dl4p1n.waypoint.data

import androidx.room.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.dl4p1n.waypoint.testing.RepoFiles
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A database file left by an earlier version of the app, opened the way the iPhone opens it: SQLite bundled with the
 * app and only the shared migrations. The iPhone has no others, so a version raised without one in
 * [SharedMigrations] would leave every iPhone unable to open its data, and until this test nothing but a real iPhone
 * would have shown it: the other shared tests only ever open a new, empty database.
 *
 * Each old file is built from the schema Room wrote for that version (shared/schemas), with one made-up row.
 */
class SharedMigrationsTest {
  private val home = Files.createTempDirectory("waypoint-upgrade-test").toFile()
  private val driver = BundledSQLiteDriver()

  @AfterTest
  fun cleanUp() {
    home.deleteRecursively()
  }

  @Test
  fun every_version_an_iphone_can_hold_opens_and_keeps_its_rows() {
    val versions = SharedMigrations.FIRST_SHARED_VERSION..WaypointDatabase.VERSION
    assertTrue(!versions.isEmpty(), "The database can't be older than when it became shared")
    for (version in versions) {
      val place = fileAt(version)
      val db = waypointDatabaseBuilder(place).build()
      try {
        runBlocking {
          assertEquals(listOf(TITLE), db.find().openItems().map { it.title }, "A version $version file lost its rows, or couldn't be opened")
          db.useReaderConnection { connection ->
            connection.usePrepared("PRAGMA user_version") { statement ->
              assertTrue(statement.step())
              assertEquals(WaypointDatabase.VERSION.toLong(), statement.getLong(0), "A version $version file wasn't brought up to date")
            }
          }
        }
      } finally {
        db.close()
      }
    }
  }

  @Test
  fun a_file_with_no_migration_to_the_current_version_is_refused() {
    // What an iPhone would do with a version raised but no shared migration written. Version 15 stands in for it:
    // only Android has the migration from there, so this shows the test above can fail.
    val place = fileAt(SharedMigrations.FIRST_SHARED_VERSION - 1)
    val db = waypointDatabaseBuilder(place).build()
    try {
      val refused = assertFailsWith<IllegalStateException> { runBlocking { db.find().openItems() } }
      assertContains(refused.message.orEmpty(), "migration")
    } finally {
      db.close()
    }
  }

  @Test
  fun the_shared_migrations_carry_on_from_where_the_android_ones_stop() {
    val steps = SharedMigrations.ALL.map { it.startVersion to it.endVersion }
    val expected = (SharedMigrations.FIRST_SHARED_VERSION until WaypointDatabase.VERSION).map { it to it + 1 }
    assertEquals(expected, steps, "One shared migration for each version since ${SharedMigrations.FIRST_SHARED_VERSION}, in order")
  }

  /** A folder holding waypoint.db as [version] of the app left it, with one open item in it. */
  private fun fileAt(version: Int): DatabasePlace {
    val folder = File(home, "v$version").apply { mkdirs() }
    val schema = Json.parseToJsonElement(RepoFiles.text("android/shared/schemas/${WaypointDatabase::class.qualifiedName}/$version.json")).jsonObject.getValue("database").jsonObject
    val connection = driver.open(File(folder, WaypointDatabase.FILE_NAME).path)
    try {
      for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
        val table = entity.text("tableName")
        connection.execSQL(entity.text("createSql").replace("\${TABLE_NAME}", table))
        for (index in entity["indices"]?.jsonArray.orEmpty()) connection.execSQL(index.jsonObject.text("createSql").replace("\${TABLE_NAME}", table))
      }
      for (query in schema.getValue("setupQueries").jsonArray) connection.execSQL(query.jsonPrimitive.content)
      connection.execSQL(insertItem(schema))
      connection.execSQL("PRAGMA user_version = $version")
    } finally {
      connection.close()
    }
    return DatabasePlace(folder.path)
  }

  /** One open item, with a value for every column of that version that has to have one. */
  private fun insertItem(schema: JsonObject): String {
    val items = schema.getValue("entities").jsonArray.map { it.jsonObject }.single { it.text("tableName") == "items" }
    val values =
      items.getValue("fields").jsonArray.map { it.jsonObject }.mapNotNull { field ->
        val column = field.text("columnName")
        val needed = field["notNull"]?.jsonPrimitive?.boolean == true && field["defaultValue"] == null
        when {
          column == "id" -> null
          column == "title" -> column to "'$TITLE'"
          column == "kind" -> column to "'Task'"
          !needed -> null
          field.text("affinity") == "TEXT" -> column to "''"
          else -> column to "0"
        }
      }
    return "INSERT INTO `items` (${values.joinToString { "`${it.first}`" }}) VALUES (${values.joinToString { it.second }})"
  }

  private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

  private companion object {
    const val TITLE = "Made up errand"
  }
}
