package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.Endpoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Seals and opens the device key, so a copy of the identity file on another phone, or after the app's data was
 * restored, can't be opened. On Android it's an AES key in the Android Keystore that can't be exported (KeystoreBox);
 * on the iPhone the key itself waits in the Keychain, only on this device (KeychainBox).
 */
interface KeyBox {
  fun seal(plain: ByteArray): ByteArray

  /**
   * The plain bytes, or null when they can't be opened here (another phone's key, a key that's gone, a damaged file).
   * Throws [KeyUnavailable] when the key is there but can't be read right now, such as an iPhone before its first
   * unlock: that's not a restore, so sync waits and tries later.
   */
  fun open(sealed: ByteArray): ByteArray?

  /** Forgets the key itself, after Stop syncing. */
  fun forget() {}
}

/** The device key is there but can't be read right now (the Keychain is locked or busy). Sync tries again later. */
class KeyUnavailable(message: String) : Exception(message)

/**
 * Where this phone stands with sync. [RESTORED] means the database has been paired before but this phone can't
 * prove who it is any more: it was restored from a backup, or its key can't be opened. It asks to pair again.
 */
enum class PairState {
  UNPAIRED,
  PAIRED,
  RESTORED,
}

/**
 * This phone's sync identity (docs/design/sync-design.md 1.5), in one small file that backups never copy: its device id, its
 * device key sealed by [box], the group, the PC it paired with, the member list, the address that worked last, how
 * far it has merged each peer's feed, what the last sync said, and where a new pairing's question about whose
 * settings to keep stands ([SettingsChoice]). A restored database can't move any of it back, and
 * a removed or restored phone can't come back by itself. The file's format is Android's, so both phones read it alike.
 */
class SyncIdentityFile(private val file: TextStorage, private val box: KeyBox) : SyncIdentity {
  private val lock = syncLock()
  private var state: JsonObject = load()

  private fun load(): JsonObject = runCatching { Json.parseToJsonElement(file.read()!!).jsonObject }.getOrDefault(JsonObject(emptyMap()))

  /** Whether the file is there at all. A phone restored from a backup has the database but not this file. */
  val exists: Boolean get() = file.exists

  override val device: String? get() = text("device")

  /** Whether a device key is stored, readable or not. */
  val hasKey: Boolean get() = text("key") != null

  /** The id this phone is paired under, or null when it isn't paired: never paired, Stop syncing, or removed by the PC. */
  val pairedDevice: String? get() = device.takeIf { hasKey }

  /** The device key, or null when there is none or it can't be opened here. Throws [KeyUnavailable] when it can't be read now. */
  fun deviceKey(): ByteArray? = lock.locked { text("key")?.let(B64::decode)?.let(box::open) }

  fun credentials(): Credentials? =
    lock.locked {
      val device = device ?: return@locked null
      deviceKey()?.let { Credentials(device, it) }
    }

  val group: String? get() = text("group")

  /** The device id of the PC this phone paired with. */
  val peer: String? get() = text("peer")

  val members: Members? get() = (snapshot()["members"] as? JsonObject)?.let { runCatching { Members.parse(it) }.getOrNull() }

  /** The name the PC goes by, for the words on screen. */
  val peerName: String? get() = peer?.let { members?.find(it)?.name }

  val lastGood: Endpoint? get() = text("last_good")?.let(Endpoint::parse)

  val syncedAt: Long? get() = long("synced_at")

  /** The listener the last sync went through. */
  val syncedWith: String? get() = text("synced_with")

  /** Why the last try didn't sync, as a reason [SyncProblems] has words for, or null. */
  val problem: String? get() = text("problem")

  /** How far apart the clocks were at the last sync, when more than 2 minutes. */
  val clockNote: Long? get() = long("clock_note")

  /** When the user last opened Pair with your PC, so a tapped pairing link is only taken within 10 minutes of it. */
  val pairingOpenedAt: Long? get() = long("pairing_opened")

  /**
   * A new pairing. Its settings wait until the first merge has seen the PC's ([SettingsChoice.CHECK]), in the same
   * write as the pairing itself, so there is no moment when the phone is paired and they would simply go.
   */
  fun savePairing(device: String, key: ByteArray, group: String, peer: String, members: Members, lastGood: Endpoint?) =
    lock.locked {
      save(
        JsonObject(
          mapOf(
            "device" to JsonPrimitive(device),
            "key" to JsonPrimitive(B64.encode(box.seal(key))),
            "group" to JsonPrimitive(group),
            "peer" to JsonPrimitive(peer),
            "members" to members.toJson(),
            "last_good" to (lastGood?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            "settings" to JsonPrimitive(SettingsChoice.CHECK),
          )
        )
      )
    }

  fun setMembers(members: Members) = put("members", members.toJson())

  fun setLastGood(endpoint: Endpoint) = put("last_good", JsonPrimitive(endpoint.toString()))

  /** After a sync went through [via]: when, any clock note, and no problem. */
  fun synced(atMs: Long, via: String, clockNote: Long?) =
    lock.locked {
      save(JsonObject(state + mapOf("synced_at" to JsonPrimitive(atMs), "synced_with" to JsonPrimitive(via), "clock_note" to (clockNote?.let(::JsonPrimitive) ?: JsonNull), "problem" to JsonNull)))
    }

  fun setProblem(reason: String?) = put("problem", reason?.let(::JsonPrimitive) ?: JsonNull)

  fun openedPairing(atMs: Long) = put("pairing_opened", JsonPrimitive(atMs))

  /**
   * Forgets the key, the group and the member list (Stop syncing, or a phone the PC removed). The file stays, marked
   * as left on purpose, so the database's change log doesn't read as a restore. [problem] is what to say.
   */
  fun forget(problem: String? = null) =
    lock.locked {
      box.forget()
      save(
        buildJsonObject {
          put("left", true)
          if (problem != null) put("problem", problem)
        }
      )
    }

  override fun kindOf(device8: String): String? {
    if (device8 == device?.take(8)) return "phone"
    return members?.devices?.firstOrNull { it.id.startsWith(device8) }?.kind?.let { if (it == "phone") "phone" else "pc" } ?: "pc"
  }

  override fun cursor(peer: String): SyncCursor? =
    (snapshot()["cursors"] as? JsonObject)?.get(peer)?.let { it as? JsonObject }?.let { c ->
      val epoch = (c["epoch"] as? JsonPrimitive)?.content ?: return null
      val seq = (c["seq"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return null
      SyncCursor(epoch, seq)
    }

  override fun cursorSettings(peer: String): String? =
    (((snapshot()["cursors"] as? JsonObject)?.get(peer) as? JsonObject)?.get("settings") as? JsonPrimitive)?.takeIf { it.isString }?.content

  override fun setCursor(peer: String, cursor: SyncCursor, settings: String) =
    lock.locked {
      val cursors = (state["cursors"] as? JsonObject).orEmpty() + (peer to JsonObject(SyncMessages.cursor(cursor) + ("settings" to JsonPrimitive(settings))))
      save(JsonObject(state + ("cursors" to JsonObject(cursors))))
    }

  override fun resetCursors() = lock.locked { save(JsonObject(state - "cursors")) }

  override val settingsChoice: String? get() = text("settings")

  override fun setSettingsChoice(choice: String?) = put("settings", choice?.let(::JsonPrimitive) ?: JsonNull)

  private fun snapshot(): JsonObject = lock.locked { state }

  private fun text(key: String): String? = (snapshot()[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

  private fun long(key: String): Long? = (snapshot()[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

  private fun put(key: String, value: JsonElement) = lock.locked { save(JsonObject(state + (key to value))) }

  private fun save(next: JsonObject) {
    state = next
    file.write(next.toString())
  }
}
