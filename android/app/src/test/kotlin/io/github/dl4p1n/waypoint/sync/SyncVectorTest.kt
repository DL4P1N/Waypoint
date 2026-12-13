package io.github.dl4p1n.waypoint.sync

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Where each vector set meets the code it checks. T4 (hlc, wire, merge, on the pure model) and T5 (crypto, qr, and
 * the client side of session) fill these in and add the set to [built], which turns its tests on for good.
 */
object SyncVectorRunner {
  val built: Set<String> = setOf("hlc", "wire", "merge", "crypto", "qr", "session")

  /**
   * A set runs once it's built. Until then it's skipped as pending, so the suite stays green. To run them anyway and
   * see each case fail as not built: ./gradlew testDebugUnitTest -PsyncVectors=all (or a list such as hlc,wire,merge).
   */
  fun switchedOn(set: String): Boolean {
    val sets = (System.getProperty("waypoint.syncVectors") ?: System.getenv("WAYPOINT_SYNC_VECTORS") ?: "").split(',').map { it.trim() }
    return set in built || "all" in sets || set in sets
  }

  fun run(vector: SyncVectorCase): Unit =
    when (vector.set) {
      "wire" -> WireVectors.run(vector)
      "crypto" -> CryptoVectors.run(vector)
      "qr" -> QrVectors.run(vector)
      "session" -> SessionVectors.run(vector)
      else -> throw NotImplementedError("Not built yet: sync/${vector.file} ${vector.id} (${vector.name}). ${task(vector.set)} builds what it checks.")
    }

  private fun task(set: String) = if (set in setOf("hlc", "wire", "merge")) "T4, the phone's data layer," else "T5, the phone's network and pairing,"
}

/** Every case in sync/vectors, run against the phone's code once that code exists (docs/sync-design.md 7). */
@RunWith(Parameterized::class)
class SyncVectorTest(private val set: String, private val file: String, private val id: String) {
  @Test
  fun matches_the_vector() {
    val vector = SyncFiles.cases(set).single { it.file == file && it.id == id }
    assumeTrue("Sync isn't built yet: the $set vectors are pending.", SyncVectorRunner.switchedOn(set))
    SyncVectorRunner.run(vector)
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{1} {2}")
    fun cases(): List<Array<String>> =
      (SyncFiles.sets.keys - SHARED).flatMap { set -> SyncFiles.cases(set).map { arrayOf(set, it.file, it.id) } }

    /** The sets the shared module runs (shared/src/commonTest), on the JVM and the iPhone simulator. */
    private val SHARED = setOf("hlc", "merge")
  }
}
