package io.github.dl4p1n.waypoint.data

import androidx.room.useReaderConnection
import io.github.dl4p1n.waypoint.core.ItemKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * The shared database opened as the iPhone opens it, through SQLite bundled with the app: on the iPhone simulator
 * (iosSimulatorArm64Test) and on the JVM (jvmTest). Android opens the same database with its own SQLite, checked by
 * the app's instrumented tests.
 */
class WaypointDatabaseTest {
  private val item =
    ItemEntity(
      kind = ItemKind.Task.name,
      title = "Read chapter 3",
      dueDate = StoredForms.storeDate(LocalDate(2026, 11, 14)),
      dueTime = StoredForms.storeTime(LocalTime(15, 30)),
      endTime = StoredForms.storeTime(LocalTime(16, 45)),
      doneAt = StoredForms.storeMoment(LocalDateTime(2026, 11, 13, 9, 5, 7)),
      repeatMinutes = 90,
      recurrence = "Week/1/",
      body = "Read chapter 3 and take notes on the parts about sorting",
      editedAt = StoredForms.storeMoment(LocalDateTime(2026, 11, 12, 22, 0, 0)),
      usualDate = "2026-11-13",
      remindBefore = 15,
      dose = false,
    )

  @Test
  fun anItemGoesInAndComesBackTheSame() = withDatabase(inMemory = true) { db ->
    val id = db.items().insert(item)
    val back = db.items().find(id)!!

    // The sync triggers fill in the uid and the time it changed, as they do on Android.
    assertEquals(item.copy(id = id, uid = back.uid, changedAt = back.changedAt), back)
    assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(back.uid), back.uid)
    assertTrue(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z""").matches(back.changedAt), back.changedAt)

    // Read back as kotlinx-datetime values.
    assertEquals(ItemKind.Task, back.itemKind)
    assertEquals(LocalDate(2026, 11, 14), back.dueOn)
    assertEquals(LocalTime(15, 30), back.dueAt)
    assertEquals(LocalTime(16, 45), back.endsAt)
    assertEquals(LocalDateTime(2026, 11, 13, 9, 5, 7), back.doneMoment)
    assertEquals(LocalDateTime(2026, 11, 12, 22, 0, 0), back.editedMoment)
    assertEquals(LocalDate(2026, 11, 13), back.usualOn)

    // An update keeps the uid, and the item shows on To do's list.
    db.items().update(back.copy(title = "Read chapter 4", uid = ""))
    val updated = db.items().find(id)!!
    assertEquals("Read chapter 4", updated.title)
    assertEquals(back.uid, updated.uid)
    assertEquals(listOf(id), db.items().observeList("2026-11-01", "2026-11-01T00:00:00").first().map { it.id })
  }

  @Test
  fun theFileKeepsItsItemsAndHasTheAndroidAppsSchema() {
    val place = databaseTestPlace() ?: return
    withDatabase(place) { db ->
      db.items().insert(item)
      // The same schema as the Android app's current version (shared/schemas/.../16.json): Room's identity hash and version.
      db.useReaderConnection { connection ->
        connection.usePrepared("SELECT identity_hash FROM room_master_table") { statement ->
          assertTrue(statement.step())
          assertEquals(IDENTITY_HASH, statement.getText(0))
        }
        connection.usePrepared("PRAGMA user_version") { statement ->
          assertTrue(statement.step())
          assertEquals(WaypointDatabase.VERSION.toLong(), statement.getLong(0))
        }
      }
    }
    withDatabase(place) { db ->
      val items = db.find().openItems()
      assertEquals(listOf("Read chapter 3"), items.map { it.title })
      assertNotEquals("", items.single().uid)
    }
  }

  private fun withDatabase(inMemory: Boolean, block: suspend (WaypointDatabase) -> Unit) {
    val place = databaseTestPlace() ?: return
    if (inMemory) open(inMemoryWaypointDatabaseBuilder(place).build(), block) else withDatabase(place, block)
  }

  private fun withDatabase(place: DatabasePlace, block: suspend (WaypointDatabase) -> Unit) = open(waypointDatabaseBuilder(place).build(), block)

  private fun open(db: WaypointDatabase, block: suspend (WaypointDatabase) -> Unit) =
    try {
      runBlocking { block(db) }
    } finally {
      db.close()
    }

  private companion object {
    /** From shared/schemas/io.github.dl4p1n.waypoint.data.WaypointDatabase/16.json, the current version. */
    const val IDENTITY_HASH = "0252355a5826fa8812dc637f26d1b089"
  }
}
