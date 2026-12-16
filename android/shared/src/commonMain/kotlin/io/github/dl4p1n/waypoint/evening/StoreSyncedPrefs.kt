package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.look.SyncedPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** The synced preferences in [store]'s preferences table, which is only asked for once something reads or writes. */
class StoreSyncedPrefs(private val store: () -> EveningStore) : SyncedPrefs {
  override suspend fun get(key: String): String? = store().preference(key)

  override suspend fun set(key: String, value: String) = store().setPreference(key, value)

  override fun observe(key: String): Flow<String?> = flow { emitAll(store().observePreference(key)) }
}
