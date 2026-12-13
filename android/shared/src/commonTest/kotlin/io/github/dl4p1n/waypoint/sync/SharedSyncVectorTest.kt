package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.testing.TestSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sync vectors for the pure model (docs/sync-design.md 7): the hybrid clock and the merge rules, every case in
 * sync/vectors/hlc and sync/vectors/merge. Both are built, so they always run; -PsyncVectors makes no difference here.
 * The app's SyncVectorTest runs the wire, crypto, qr and session sets on the phone's own code.
 */
class SharedSyncVectorTest {
  private fun runSet(set: String, run: (SyncVectorCase) -> Unit) {
    val cases = SyncFiles.cases(set)
    assertTrue(cases.isNotEmpty(), "No $set vectors under ${TestSettings.REPO_ROOT}/sync")
    val failures = cases.mapNotNull { case -> runCatching { run(case) }.exceptionOrNull()?.let { "$case: ${it.message}" } }
    assertEquals(emptyList(), failures)
  }

  @Test
  fun every_hlc_vector_matches() = runSet("hlc", HlcVectors::run)

  @Test
  fun every_merge_vector_matches() = runSet("merge", MergeVectors::run)
}
