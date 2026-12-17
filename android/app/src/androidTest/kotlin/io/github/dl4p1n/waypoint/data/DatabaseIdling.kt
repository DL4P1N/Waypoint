package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.compose.ui.test.IdlingResource
import androidx.compose.ui.test.junit4.ComposeTestRule
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs an in-memory database's queries where a screen test can see them. Compose's waitForIdle knows nothing of Room's
 * own threads, so a test could look at the screen before the rows it just added had been read. Registered with the
 * test rule, it keeps the rule waiting until every query and transaction has finished, and the screen has drawn what
 * they read.
 */
class DatabaseIdling : Executor, IdlingResource {
  private val threads = Executors.newCachedThreadPool()
  private val running = AtomicInteger()

  override fun execute(command: Runnable) {
    running.incrementAndGet()
    try {
      threads.execute {
        try {
          command.run()
        } finally {
          running.decrementAndGet()
        }
      }
    } catch (e: RuntimeException) {
      running.decrementAndGet()
      throw e
    }
  }

  override val isIdleNow: Boolean
    get() = running.get() == 0

  override fun getDiagnosticMessageIfBusy(): String? = if (isIdleNow) null else "The database has ${running.get()} queries running."

  companion object {
    /** An in-memory database whose work [rule] waits for. */
    fun inMemory(context: Context, rule: ComposeTestRule): WaypointDatabase {
      val idling = DatabaseIdling()
      rule.registerIdlingResource(idling)
      return WaypointDatabase.inMemory(context, idling)
    }
  }
}
