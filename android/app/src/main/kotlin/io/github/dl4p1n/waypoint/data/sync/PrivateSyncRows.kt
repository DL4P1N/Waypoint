package io.github.dl4p1n.waypoint.data.sync

import android.content.Context
import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.sync.engine.PrivateRows
import io.github.dl4p1n.waypoint.sync.engine.StoredPrivateRows
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Android's [PrivateRows] for the shared sync engine: synced rows the phone keeps out of its database (the PC's bank
 * profiles), in sync_private.xml, which backup_rules.xml and data_extraction_rules.xml leave out of Android's backups,
 * as calendar links are. Each row is kept by "table/uid" as the same text [StoredPrivateRows] writes, so the rows a
 * phone kept before the shared engine read back as they were. A restored phone starts without them, and its next sync
 * after pairing again brings them back. [changes] moves on after every write, so the pages that read them can read
 * them again. Nothing here is ever logged.
 */
class PrivateSyncRows(private val prefs: SharedPreferences) : PrivateRows {
  private val changed = MutableStateFlow(0)

  val changes: StateFlow<Int> get() = changed

  override fun read(): Map<String, Map<String, Any?>> =
    prefs.all.mapNotNull { (key, value) -> (value as? String)?.let { text -> runCatching { key to StoredPrivateRows.decode(text) }.getOrNull() } }.toMap()

  /** One row's columns, or null when there's none. */
  fun row(table: String, uid: String): Map<String, Any?>? = prefs.getString("$table/$uid", null)?.let { runCatching { StoredPrivateRows.decode(it) }.getOrNull() }

  override fun write(changes: Map<String, Map<String, Any?>?>) {
    if (changes.isEmpty()) return
    val edit = prefs.edit()
    for ((key, row) in changes) if (row == null) edit.remove(key) else edit.putString(key, StoredPrivateRows.encode(row))
    edit.commit()
    changed.value += 1
  }

  companion object {
    const val FILE = "sync_private"

    fun open(context: Context) = PrivateSyncRows(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))
  }
}
