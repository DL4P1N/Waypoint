package io.github.dl4p1n.waypoint.sync.engine

import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What a paired phone does when its change log moves (docs/design/sync-design.md 2.6), the same on Android and the iPhone:
 * a change asks for a sync soon ([syncSoon], which waits 5 seconds so a burst of edits is one sync). A change seen
 * while a sync runs or just after it ([quiet]) may be what that sync merged in, so it's checked again once the quiet
 * is over, and syncs only if a change made here is newer than what the last sync could send ([unsent]). What a merge
 * wrote carries the PC's via and never counts, so merged rows can't start sync after sync.
 *
 * The caller says only paired phones' changes ([changed]); this never looks at pairing.
 */
class SyncOnChange(
  private val scope: CoroutineScope,
  private val quiet: () -> Boolean,
  private val unsent: suspend () -> Boolean,
  private val syncSoon: () -> Unit,
  /** Whether a sync asked for is still waiting to start, so a check after the quiet doesn't put it off. */
  private val soonWaiting: () -> Boolean = { false },
  private val checkMs: Long = QUIET_CHECK_MS,
) {
  constructor(
    scope: CoroutineScope,
    engine: SyncEngine,
    syncSoon: () -> Unit,
    soonWaiting: () -> Boolean = { false },
  ) : this(scope, engine::quiet, engine::changesUnsent, syncSoon, soonWaiting)

  @Volatile private var recheck: Job? = null

  /** The change log moved on a paired phone. */
  fun changed() {
    if (!quiet()) syncSoon() else recheckAfterQuiet()
  }

  private fun recheckAfterQuiet() {
    // A newer change starts the wait again, so the check always reads after the last change seen.
    recheck?.cancel()
    recheck =
      scope.launch {
        do {
          delay(checkMs)
        } while (quiet())
        val waiting =
          try {
            unsent()
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            false
          }
        if (waiting && !soonWaiting()) syncSoon()
      }
  }

  companion object {
    const val QUIET_CHECK_MS = 1_000L
  }
}
