package io.github.dl4p1n.waypoint.look

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Preferences that sync with the PC: the phone's preferences table, one row per key with uid pref:<key>. */
interface SyncedPrefs {
  suspend fun get(key: String): String?

  suspend fun set(key: String, value: String)

  /** The key's value now and after each change, null while there's none. */
  fun observe(key: String): Flow<String?>
}

/**
 * The look picked in Settings, Look, kept in the synced preferences under the PC's own keys: [ACCENT] ("amber") and
 * [BACKGROUND] ("sepia"), so a pick on any device shows on the others after a sync, newest pick winning. A copy stays
 * in [local] under [LOCAL_ACCENT] and [LOCAL_BACKGROUND], so the app opens in its colours before the database is read.
 *
 * Before the look synced, each phone kept its picks only in [local]. The first [follow] copies them into the synced
 * preferences once ([MOVED] marks it done), unless the database already has a value for that key, so nobody loses
 * their pick.
 */
class LookSync(private val local: KeyValues, private val synced: SyncedPrefs) {
  /** This device's copy of the pick under the synced [key]. */
  fun saved(key: String): String? = local.getString(localKey(key))

  /** Puts a pick made here (already kept in local under [localKey]) in the synced preferences, where the next sync takes it to the other devices. */
  suspend fun send(key: String, value: String) = synced.set(key, value)

  /**
   * Copies this device's old picks across once, then follows the synced values until cancelled: each one that differs
   * from this device's copy is kept here and handed to [changed] with its synced key.
   */
  suspend fun follow(changed: (key: String, value: String) -> Unit) {
    moveOnce()
    merge(*KEYS.map { key -> synced.observe(key).filterNotNull().distinctUntilChanged().map { key to it } }.toTypedArray()).collect { (key, value) ->
      if (saved(key) != value) {
        local.putString(localKey(key), value)
        changed(key, value)
      }
    }
  }

  /** The one-time copy of this device's picks into the synced preferences. */
  suspend fun moveOnce() {
    if (local.getBoolean(MOVED) == true) return
    for (key in KEYS) {
      val mine = saved(key) ?: continue
      if (synced.get(key) == null) synced.set(key, mine)
    }
    local.putBoolean(MOVED, true)
  }

  companion object {
    /** The synced accent, the PC's "theme" preference. */
    const val ACCENT = "theme"

    /** The synced background, the PC's "theme_background" preference. */
    const val BACKGROUND = "theme_background"

    /** Where each phone has kept its accent. */
    const val LOCAL_ACCENT = "theme"

    /** Where each phone has kept its background. */
    const val LOCAL_BACKGROUND = "look_background"

    /** Set once this device's picks have been copied into the synced preferences. */
    const val MOVED = "look_synced"

    val KEYS = listOf(ACCENT, BACKGROUND)

    fun localKey(key: String): String = if (key == BACKGROUND) LOCAL_BACKGROUND else LOCAL_ACCENT
  }
}
