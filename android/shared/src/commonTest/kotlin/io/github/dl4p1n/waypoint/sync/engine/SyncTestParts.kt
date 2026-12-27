package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncPlace
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import kotlin.time.Instant
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A key box that only opens what this "install" sealed, like a Keystore or Keychain key that stays on one phone. */
class MemoryBox(private val install: Byte = 1) : KeyBox {
  var forgotten = false

  /** Like an iPhone's Keychain before the first unlock: the key is there but can't be read. */
  var locked = false

  override fun seal(plain: ByteArray) = byteArrayOf(install) + plain

  override fun open(sealed: ByteArray) = if (locked) throw KeyUnavailable("locked") else if (!forgotten && sealed.firstOrNull() == install) sealed.copyOfRange(1, sealed.size) else null

  override fun forget() {
    forgotten = true
  }
}

/** The phone's synced data in memory: a feed to push, and what was merged from the PC. */
class MemoryStore : SyncStore {
  var epoch = "cGhvbmUgZmVlZCBlcG9jaA"
  val feed = ArrayList<Pair<Long, SyncRecord>>()
  val merged = ArrayList<SyncRecord>()
  private val staged = ArrayList<SyncRecord>()
  val cursors = HashMap<String, SyncCursor>()

  override suspend fun device() = error("not used")

  override suspend fun epoch() = epoch

  override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int, after: SyncPlace?): SyncPage {
    val reset = since.epoch != epoch
    val from = if (reset) 0 else since.seq
    val page = feed.filter { it.first > from }.take(maxRecords)
    val more = feed.count { it.first > from } > page.size
    return SyncPage(page.map { it.second }, page.lastOrNull()?.first ?: from, more, reset)
  }

  override suspend fun stage(peer: String, records: List<SyncRecord>) {
    staged += records
  }

  override suspend fun dropStaged(peer: String) = staged.clear()

  override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult {
    merged += staged
    val n = staged.size
    staged.clear()
    cursors[peer] = through
    return SyncMergeResult(n, emptyList(), null)
  }

  override suspend fun cursorFor(peer: String) = cursors[peer]
}

fun madeUpItem(uid: String, title: String, stamp: String) =
  SyncRecord(
    "items",
    uid,
    stamp,
    null,
    mapOf(
      "kind" to SyncGroup(stamp, null, buildJsonObject { put("kind", "Task") }),
      "text" to
        SyncGroup(
          stamp,
          null,
          buildJsonObject {
            put("title", title)
            put("body", JsonPrimitive(null as String?))
            put("edited_at", JsonPrimitive(null as String?))
          },
        ),
    ),
  )
