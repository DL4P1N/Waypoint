package io.github.dl4p1n.waypoint.data.sync

import java.time.Instant
import kotlinx.serialization.json.JsonObject

/**
 * One group of a record: columns that merge as one unit (docs/sync-design.md 1.2). [base] is the stamp of the last
 * value from another device that this device's own edits started from, or null.
 */
data class SyncGroup(val stamp: String, val base: String?, val value: JsonObject)

/**
 * One row's whole state on the wire, as sync/schema.json describes it: its table, uid, birth stamp, and either its
 * groups or, once deleted, the stamp of the delete.
 */
data class SyncRecord(val table: String, val uid: String, val born: String, val gone: String?, val groups: Map<String, SyncGroup>) {
  val isGone: Boolean get() = gone != null
}

/** How far one device has merged another's feed: the feed's epoch and the last change number taken. */
data class SyncCursor(val epoch: String, val seq: Long)

/**
 * One page of a device's feed, in change order. [through] is the change number of the last record looked at, sent or
 * left out. [reset] means the cursor asked for was from an old epoch, so this page starts the whole feed again.
 */
data class SyncPage(val records: List<SyncRecord>, val through: Long, val more: Boolean, val reset: Boolean)

/**
 * What one merge did: how many records it took in, the table/uid of each row in the user's own tables it inserted,
 * changed or deleted, and why nothing was merged ("clocks"), or null.
 */
data class SyncMergeResult(val merged: Int, val written: List<String>, val refused: String?)

/**
 * The phone's synced data, as the session code sees it (docs/sync-design.md 2.6). The twin of the PC's ISyncStore in
 * Waypoint.Core. The phone's data layer (T4) implements it over Room, and must give the answers in sync/vectors.
 */
interface SyncStore {
  /** This device's id, 32 lowercase hex characters. Its first 8 are the device part of its stamps. */
  suspend fun device(): String

  /** The feed's epoch, made when sync is turned on and again after a restore. */
  suspend fun epoch(): String

  /**
   * Changes after [since], in change order: at most [maxRecords] records or [maxBytes] bytes. A record whose via is
   * [peer], unchanged here since, is left out. A cursor from another epoch gives the feed from the start, with reset.
   */
  suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int): SyncPage

  /** Keeps a page from a peer until the last one is in. Nothing is merged yet. */
  suspend fun stage(peer: String, records: List<SyncRecord>)

  /** Forgets what was staged from the peer, for a session that broke off before its last page. */
  suspend fun dropStaged(peer: String)

  /**
   * Merges everything staged from the peer in one write, following every rule in docs/sync-design.md 2.7, then moves
   * the peer's cursor to [through]. A merge that is refused or fails changes nothing and leaves the cursor alone.
   */
  suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult

  /**
   * How far this phone has merged the peer's feed, or null before the first merge. Cursors live beside the database,
   * not in it (docs/sync-design.md 1.5), so a restored database can't move them back.
   */
  suspend fun cursorFor(peer: String): SyncCursor?
}
