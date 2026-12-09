package io.github.dl4p1n.waypoint.data.sync

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * What sync keeps beside the database, never in it (docs/sync-design.md 1.5): this phone's device id and how far it
 * has merged each peer's feed. A restored database can't move these back. T5 adds the device key (encrypted with a
 * Keystore key) and the member list; the data layer only needs these.
 */
interface SyncIdentity {
  /** This device's id, 32 lowercase hex characters, or null before the phone pairs. */
  val device: String?

  /** "phone" or "pc", for the 8 hex device part of a stamp, as the member list says. */
  fun kindOf(device8: String): String? = if (device8 == device?.take(8)) "phone" else "pc"

  fun cursor(peer: String): SyncCursor?

  fun setCursor(peer: String, cursor: SyncCursor)

  /** Every peer reads this phone's feed again from the start (after a restore). */
  fun resetCursors()
}

/** An identity held in memory, for tests. */
class MemorySyncIdentity(override val device: String?) : SyncIdentity {
  private val cursors = HashMap<String, SyncCursor>()

  override fun cursor(peer: String) = cursors[peer]

  override fun setCursor(peer: String, cursor: SyncCursor) {
    cursors[peer] = cursor
  }

  override fun resetCursors() = cursors.clear()
}

/**
 * The identity in a small file in the app's no-backup folder (Context.noBackupFilesDir), which Android never puts in
 * Auto Backup, so a phone restored from a backup starts unpaired. It holds no key yet; T5 adds that, encrypted.
 */
class FileSyncIdentity(private val file: File) : SyncIdentity {
  private var state: JsonObject = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrDefault(JsonObject(emptyMap()))

  override val device: String? get() = (state["device"])?.jsonPrimitive?.content

  @Synchronized
  fun setDevice(device: String) = save(JsonObject(state + ("device" to kotlinx.serialization.json.JsonPrimitive(device))))

  override fun cursor(peer: String): SyncCursor? =
    (state["cursors"] as? JsonObject)?.get(peer)?.jsonObject?.let { SyncCursor(it.getValue("epoch").jsonPrimitive.content, it.getValue("seq").jsonPrimitive.long) }

  @Synchronized
  override fun setCursor(peer: String, cursor: SyncCursor) {
    val cursors = (state["cursors"] as? JsonObject).orEmpty() + (peer to buildJsonObject {
      put("epoch", cursor.epoch)
      put("seq", cursor.seq)
    })
    save(JsonObject(state + ("cursors" to JsonObject(cursors))))
  }

  @Synchronized override fun resetCursors() = save(JsonObject(state - "cursors"))

  private fun save(next: JsonObject) {
    state = next
    val partial = File(file.parentFile, file.name + ".partial")
    partial.writeText(next.toString())
    partial.renameTo(file)
  }
}
