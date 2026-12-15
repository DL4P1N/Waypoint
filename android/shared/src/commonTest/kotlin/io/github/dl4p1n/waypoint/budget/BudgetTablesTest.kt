package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The budget tables' migration SQL is Room's own for those tables, from its exported schema. */
class BudgetTablesTest {
  @Test
  fun the_migration_sql_is_rooms_schema() {
    val schema = Json.parseToJsonElement(RepoFiles.text("android/shared/schemas/io.github.dl4p1n.waypoint.data.WaypointDatabase/${WaypointDatabase.VERSION}.json"))
    val rooms = mutableListOf<String>()
    for (entity in schema.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }) {
      val table = entity.getValue("tableName").jsonPrimitive.content
      rooms += entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
      entity["indices"]?.jsonArray?.forEach { rooms += it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table) }
    }
    for (sql in BudgetTables.SQL) assertEquals(true, sql in rooms, sql)
    // A later step adds repayments.also_key, so the table's first form is the schema's without it.
    for (sql in PaymentAppTables.SQL) assertEquals(true, sql in rooms.map { it.replace("`also_key` TEXT, ", "") }, sql)

    val run = mutableListOf<String>()
    BudgetTables.create { run += it }
    PaymentAppTables.create { run += it }
    assertEquals(BudgetTables.SQL + PaymentAppTables.SQL, run)
  }
}
