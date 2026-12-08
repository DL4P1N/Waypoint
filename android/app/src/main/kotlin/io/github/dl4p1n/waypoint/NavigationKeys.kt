package io.github.dl4p1n.waypoint

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object Main : NavKey

/** The add and edit screen. An item id of 0 adds a new item. */
@Serializable data class Edit(val itemId: Long = 0) : NavKey
