package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.todo.TodoDemo
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The phone's local time now, in whatever zone it's in. */
@OptIn(ExperimentalTime::class)
fun localNow(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

/**
 * What a test launch asks for, from its launch arguments (CI's screenshots; see .github/workflows/ios.yml). An
 * ordinary launch from the home screen has none of these, so it opens the saved database as it is.
 * - `-waypointDemo`: start from an empty database with a few made-up items (TodoDemo).
 * - `-waypointAdd <text>`: add a line as the capture box would, after any demo items.
 * - `-waypointPages`: open with the page list showing.
 */
data class LaunchOptions(val demo: Boolean = false, val add: String? = null, val pages: Boolean = false) {
  companion object {
    const val DEMO = "-waypointDemo"
    const val ADD = "-waypointAdd"
    const val PAGES = "-waypointPages"

    fun read(arguments: List<String>): LaunchOptions =
      LaunchOptions(
        demo = DEMO in arguments,
        add = arguments.indexOf(ADD).takeIf { it >= 0 }?.let { arguments.getOrNull(it + 1) }?.takeIf { it.isNotBlank() },
        pages = PAGES in arguments,
      )
  }
}

/** Puts in the demo items and adds the line a test launch asked for, in that order. */
suspend fun LaunchOptions.applyTo(store: TodoStore, model: TodoModel) {
  if (demo) TodoDemo.items(localNow().date).forEach { store.insert(it) }
  add?.let(model::add)
}
