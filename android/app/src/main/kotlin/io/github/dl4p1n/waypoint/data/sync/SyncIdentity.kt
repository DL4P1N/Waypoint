package io.github.dl4p1n.waypoint.data.sync

/**
 * What sync keeps beside the database, never in it (docs/sync-design.md 1.5): this phone's device id and how far it
 * has merged each peer's feed. A restored database can't move these back. The phone's own file, with the device key
 * and the member list, is io.github.dl4p1n.waypoint.sync.SyncIdentityFile; the data layer only needs these.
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
