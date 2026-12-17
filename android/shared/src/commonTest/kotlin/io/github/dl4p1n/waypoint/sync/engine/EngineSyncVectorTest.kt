package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.SyncFiles
import io.github.dl4p1n.waypoint.sync.SyncVectorCase
import io.github.dl4p1n.waypoint.testing.TestSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
    assertTrue(NeverSent.holdsBack("preferences", "pref:teller_setup"))
    assertTrue(!NeverSent.holdsBack("preferences", "pref:monthly_budget_cents"))
  }
}
