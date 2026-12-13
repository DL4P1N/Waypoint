package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.testing.TestSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sync vectors for the shared code (docs/sync-design.md 7): the hybrid clock, the merge rules, pairing's crypto
 * and the pairing QR and typed code: every case in sync/vectors/hlc, merge, crypto.json and qr.json. All are built, so
 * they always run; -PsyncVectors makes no difference here. The app's SyncVectorTest runs the wire and session sets on
 * the phone's own database and network code.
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

  @Test
  fun every_crypto_vector_matches() = runSet("crypto", CryptoVectors::run)

  @Test
  fun every_qr_vector_matches() = runSet("qr", QrVectors::run)
}
