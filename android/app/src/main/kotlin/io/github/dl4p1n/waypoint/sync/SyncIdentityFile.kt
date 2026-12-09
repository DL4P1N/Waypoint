package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncIdentity
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Seals and opens the device key. On the phone it's an AES key in the Android Keystore that can't be exported and
 * never leaves the phone ([KeystoreBox]), so a copy of the identity file on another phone, or after the app's data
 * was restored, can't be opened.
 */
interface KeyBox {
  fun seal(plain: ByteArray): ByteArray

  /** The plain bytes, or null when they can't be opened here (another phone's key, a key that's gone, a damaged file). */
  fun open(sealed: ByteArray): ByteArray?

  /** Forgets the key itself, after Stop syncing. */
  fun forget() {}
}

/**
 * Where this phone stands with sync. [Restored] means the database has been paired before but this phone can't
 * prove who it is any more: it was restored from a backup, or its key can't be opened. It asks to pair again.
 */
enum class PairState {
  UNPAIRED,
  PAIRED,
  RESTORED,
}

/**
 * This phone's sync identity (docs/sync-design.md 1.5), in one small file in the app's no-backup folder, which Auto
 * Backup and device transfer never copy: its device id, its device key sealed by [box], the group, the PC it paired
 * with, the member list, the address that worked last, how far it has merged each peer's feed, and what the last
 * sync said. A restored database can't move any of it back, and a removed or restored phone can't come back by
 * itself.
 */
class SyncIdentityFile(private val file: File, private val box: KeyBox) : SyncIdentity {
  private var state: JsonObject = load()

  private fun load(): JsonObject = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrDefault(JsonObject(emptyMap()))

  /** Whether the file is there at all. A phone restored from Auto Backup has the database but not this file. */
  val exists: Boolean get() = file.exists()

  override val device: String? @Synchronized get() = text("device")

  /** Whether a device key is stored, readable or not. */
  val hasKey: Boolean @Synchronized get() = text("key") != null

  /** The device key, or null when there is none or it can't be opened here. */
  @Synchronized
  fun deviceKey(): ByteArray? = text("key")?.let(B64::decode)?.let(box::open)

  fun credentials(): Credentials? {
    val device = device ?: return null
    return deviceKey()?.let { Credentials(device, it) }
  }

  val group: String? @Synchronized get() = text("group")

  /** The device id of the PC this phone paired with. */
  val peer: String? @Synchronized get() = text("peer")

  val members: Members? @Synchronized get() = (state["members"] as? JsonObject)?.let { runCatching { Members.parse(it) }.getOrNull() }

  /** The name the PC goes by, for the words on screen. */
  val peerName: String? get() = peer?.let { members?.find(it)?.name }

  val lastGood: Endpoint? @Synchronized get() = text("last_good")?.let(Endpoint::parse)

  val syncedAt: Long? @Synchronized get() = long("synced_at")

  /** The listener the last sync went through. */
  val syncedWith: String? @Synchronized get() = text("synced_with")

  /** Why the last try didn't sync, as a reason [SyncProblems] has words for, or null. */
  val problem: String? @Synchronized get() = text("problem")

  /** How far apart the clocks were at the last sync, when more than 2 minutes. */
  val clockNote: Long? @Synchronized get() = long("clock_note")

  /** When the user last opened Pair with your PC, so a tapped pairing link is only taken within 10 minutes of it. */
  val pairingOpenedAt: Long? @Synchronized get() = long("pairing_opened")

  @Synchronized
  fun savePairing(device: String, key: ByteArray, group: String, peer: String, members: Members, lastGood: Endpoint?) {
    save(
      JsonObject(
        mapOf(
          "device" to JsonPrimitive(device),
          "key" to JsonPrimitive(B64.encode(box.seal(key))),
          "group" to JsonPrimitive(group),
          "peer" to JsonPrimitive(peer),
          "members" to members.toJson(),
          "last_good" to (lastGood?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        )
      )
    )
  }

  @Synchronized fun setMembers(members: Members) = put("members", members.toJson())

  @Synchronized fun setLastGood(endpoint: Endpoint) = put("last_good", JsonPrimitive(endpoint.toString()))

  /** After a sync went through [via]: when, any clock note, and no problem. */
  @Synchronized
  fun synced(atMs: Long, via: String, clockNote: Long?) {
    save(JsonObject(state + mapOf("synced_at" to JsonPrimitive(atMs), "synced_with" to JsonPrimitive(via), "clock_note" to (clockNote?.let(::JsonPrimitive) ?: JsonNull), "problem" to JsonNull)))
  }

  @Synchronized fun setProblem(reason: String?) = put("problem", reason?.let(::JsonPrimitive) ?: JsonNull)

  @Synchronized fun openedPairing(atMs: Long) = put("pairing_opened", JsonPrimitive(atMs))

  /**
   * Forgets the key, the group and the member list (Stop syncing, or a phone the PC removed). The file stays, marked
   * as left on purpose, so the database's change log doesn't read as a restore. [problem] is what to say.
   */
  @Synchronized
  fun forget(problem: String? = null) {
    box.forget()
    save(buildJsonObject {
      put("left", true)
      if (problem != null) put("problem", problem)
    })
  }

  override fun kindOf(device8: String): String? {
    if (device8 == device?.take(8)) return "phone"
    return members?.devices?.firstOrNull { it.id.startsWith(device8) }?.kind?.let { if (it == "phone") "phone" else "pc" } ?: "pc"
  }

  @Synchronized
  override fun cursor(peer: String): SyncCursor? =
    (state["cursors"] as? JsonObject)?.get(peer)?.let { it as? JsonObject }?.let { c ->
      val epoch = (c["epoch"] as? JsonPrimitive)?.content ?: return null
      val seq = (c["seq"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return null
      SyncCursor(epoch, seq)
    }

  @Synchronized
  override fun setCursor(peer: String, cursor: SyncCursor) {
    val cursors = (state["cursors"] as? JsonObject).orEmpty() + (peer to SyncMessages.cursor(cursor))
    put("cursors", JsonObject(cursors))
  }

  @Synchronized override fun resetCursors() = save(JsonObject(state - "cursors"))

  private fun text(key: String): String? = (state[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

  private fun long(key: String): Long? = (state[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

  private fun put(key: String, value: JsonElement) = save(JsonObject(state + (key to value)))

  private fun save(next: JsonObject) {
    state = next
    file.parentFile?.mkdirs()
    val partial = File(file.parentFile, file.name + ".partial")
    partial.writeText(next.toString())
    if (!partial.renameTo(file)) {
      file.delete()
      partial.renameTo(file)
    }
  }
}
