package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.SyncFiles
import io.github.dl4p1n.waypoint.sync.SyncVectorCase
import io.github.dl4p1n.waypoint.testing.TestSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The sync vectors for the shared engine (docs/design/sync-design.md 7): every case in sync/vectors/wire (the codec, rows to
 * records and back) and sync/vectors/session (framing, and the phone's side of each session), on the JVM, the Android
 * host and the iPhone simulator. Both phones run this one engine, so these are the phone's only run of these sets.
 */
class EngineSyncVectorTest {
  private fun runSet(set: String, run: (SyncVectorCase) -> Unit) {
    val cases = SyncFiles.cases(set)
    assertTrue(cases.isNotEmpty(), "No $set vectors under ${TestSettings.REPO_ROOT}/sync")
    val failures = cases.mapNotNull { case -> runCatching { run(case) }.exceptionOrNull()?.let { "$case: ${it.message}" } }
    assertEquals(emptyList(), failures)
  }

  @Test
  fun every_wire_vector_matches() = runSet("wire", WireVectors::run)

  @Test
  fun every_session_vector_matches() = runSet("session", SessionVectors::run)

  @Test
  fun the_keys_that_never_leave_their_device_are_the_schemas() {
    assertEquals(mapOf("preferences" to NeverSent.PREFERENCE_KEYS), NeverSent.inSchema(SyncFiles.schema))
  }

  @Test
  fun only_the_schemas_listed_preferences_sync() {
    val preferences = SyncFiles.schema.getValue("tables").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "preferences" }
    val only = preferences.getValue("only_keys").jsonArray.map { "pref:" + it.jsonPrimitive.content }
    val schema = VectorSchema.schema
    assertEquals(only.toSet(), schema.table("preferences")!!.onlyUids)
    assertTrue(only.all { schema.syncs("preferences", it) })
    for (uid in NeverSent.PREFERENCE_KEYS.map { "pref:$it" } + listOf("pref:ai.base_url", "theme", "pref:Theme", "")) assertFalse(schema.syncs("preferences", uid), uid)
    assertTrue(schema.syncs("items", "1a000000-0000-4000-8000-000000000001"))
  }
}
