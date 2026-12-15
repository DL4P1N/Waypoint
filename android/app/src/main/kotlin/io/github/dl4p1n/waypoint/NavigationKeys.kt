package io.github.dl4p1n.waypoint

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * The app's pages: the four in the bottom bar, and the ones More opens. Each is a typed route, saved across process
 * death. To add a page, add a route here and one line to Pages (Pages.kt).
 */
@Serializable
sealed interface Route : NavKey {
  /** Home, the start page: a glance at everything. */
  @Serializable data object Home : Route

  /** To do, only the tasks. */
  @Serializable data object Todo : Route

  @Serializable data object Week : Route

  @Serializable data object Lists : Route

  @Serializable data object Notes : Route

  @Serializable data object Budget : Route

  @Serializable data object History : Route

  @Serializable data object Settings : Route

  /** Bedtime's settings and tonight's plan, from More. */
  @Serializable data object Bedtime : Route

  /** Find anywhere, from More's magnifier. */
  @Serializable data object Find : Route
}

/** The add and edit screen, over any page. An item id of 0 adds a new item. */
@Serializable data class Edit(val itemId: Long = 0) : NavKey
