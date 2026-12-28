package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncPlace
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import kotlin.time.Instant

/**
 * The phone's synced data, as the session code sees it (docs/design/sync-design.md 2.6). The twin of the PC's ISyncStore in
 * Waypoint.Core. [RoomSyncStore] implements it over the shared database, and must give the answers in sync/vectors.
 */
interface SyncStore {
  /** This device's id, 32 lowercase hex characters. Its first 8 are the device part of its stamps. */
  suspend fun device(): String

  /** The feed's epoch, made when sync is turned on and again after a restore. */
  suspend fun epoch(): String

  /**
   * Changes after [since], in change order: at most [maxRecords] records or [maxBytes] bytes. A record whose via is
   * [peer], unchanged here since, is left out. A cursor from another epoch gives the feed from the start, with reset.
   * [after] is the last page's [SyncPage.after], when that page ended inside the change number after [since].
   */
  suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int, after: SyncPlace? = null): SyncPage

  /** Keeps a page from a peer until the last one is in. Nothing is merged yet. */
  suspend fun stage(peer: String, records: List<SyncRecord>)

  /** Forgets what was staged from the peer, for a session that broke off before its last page. */
  suspend fun dropStaged(peer: String)

  /**
   * The connection broke partway through the peer's feed: the pages staged so far are kept, with where they started
   * ([from], this phone's cursor then) and how far they go ([through]), so the next session can go on from there
   * rather than fetch them all again. Nothing is merged. A store that can't keep them drops them.
   */
  suspend fun keepStaged(peer: String, from: SyncCursor?, through: SyncCursor) = dropStaged(peer)

  /**
   * How far the pages kept by [keepStaged] go, when they started at [from] and that is still this phone's cursor for
   * the peer, in the feed [epoch]. Null when nothing is kept or it no longer fits; what was kept is then dropped.
   */
  suspend fun stagedThrough(peer: String, from: SyncCursor?, epoch: String): SyncCursor? = null

  /**
   * Merges everything staged from the peer in one write, following every rule in docs/design/sync-design.md 2.7, then moves
   * the peer's cursor to [through]. A merge that is refused or fails changes nothing and leaves the cursor alone.
   */
  suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult

  /**
   * How far this phone has merged the peer's feed, or null before the first merge. Cursors live beside the database,
   * not in it (docs/design/sync-design.md 1.5), so a restored database can't move them back.
   */
  suspend fun cursorFor(peer: String): SyncCursor?

  /**
   * The peer's feed started over (another epoch than [cursorFor]'s, or there's no cursor to tell by), so it may have
   * lost what it sent here: from now on [readFeed] gives it those records too.
   */
  suspend fun offerAgain(peer: String) {}
}

/**
 * What sync keeps beside the database, never in it (docs/design/sync-design.md 1.5): this phone's device id and how far it
 * has merged each peer's feed. A restored database can't move these back. The phone's own file, with the device key
 * and the member list, is [SyncIdentityFile]; the data layer only needs these.
 */
interface SyncIdentity {
  /** This device's id, 32 lowercase hex characters, or null before the phone pairs. */
  val device: String?

  /** "phone" or "pc", for the 8 hex device part of a stamp, as the member list says. */
  fun kindOf(device8: String): String? = if (device8 == device?.take(8)) "phone" else "pc"

  fun cursor(peer: String): SyncCursor?

  /** [settings] is the settings the version that merged this far syncs, for [cursorSettings]. */
  fun setCursor(peer: String, cursor: SyncCursor, settings: String)

  /** The settings the version that set [peer]'s cursor syncs, or null when it didn't say. */
  fun cursorSettings(peer: String): String?

  /** Every peer reads this phone's feed again from the start (after a restore). */
  fun resetCursors()

  /**
   * Where "Which settings do you want to keep?" stands for this pairing ([SettingsChoice]), or null when there's
   * nothing to settle. Kept beside the database like the cursors, so closing the app can't lose it.
   */
  val settingsChoice: String? get() = null

  fun setSettingsChoice(choice: String?) {}
}

/** An identity held in memory, for tests. */
class MemorySyncIdentity(override val device: String?) : SyncIdentity {
  private val cursors = HashMap<String, Pair<SyncCursor, String>>()

  override fun cursor(peer: String) = cursors[peer]?.first

  override fun cursorSettings(peer: String) = cursors[peer]?.second

  override fun setCursor(peer: String, cursor: SyncCursor, settings: String) {
    cursors[peer] = cursor to settings
  }

  override fun resetCursors() = cursors.clear()

  override var settingsChoice: String? = null
    private set

  override fun setSettingsChoice(choice: String?) {
    settingsChoice = choice
  }
}

/** What a merge changed, for the app to act on: the local ids of To do items it finished or deleted. */
data class MergeSummary(val written: List<String>, val itemsClosed: List<Long>)
