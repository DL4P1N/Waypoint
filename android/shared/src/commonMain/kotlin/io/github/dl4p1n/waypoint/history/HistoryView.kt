package io.github.dl4p1n.waypoint.history

import io.github.dl4p1n.waypoint.core.prefs.KeyValues

/**
 * Which view History was last left on, kept between launches as the PC and the Android app keep it, under Android's
 * own key. A view that can't be read (or none yet) is All.
 */
object HistoryView {
  /** The Android app's settings key for it. */
  const val KEY = "history_view"

  fun read(prefs: KeyValues): HistoryFilter = HistoryFilter.find(prefs.getString(KEY))

  fun save(prefs: KeyValues, view: HistoryFilter) = prefs.putString(KEY, view.name)
}
