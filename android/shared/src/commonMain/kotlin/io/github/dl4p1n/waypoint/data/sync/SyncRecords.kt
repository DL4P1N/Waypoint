package io.github.dl4p1n.waypoint.data.sync

import kotlinx.serialization.json.JsonObject

/**
 * One group of a record: columns that merge as one unit (docs/design/sync-design.md 1.2). [base] is the stamp of the last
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
 * One page of a device's feed, in change order. [through] is the last change number read to its end, sent or left
 * out. [reset] means the cursor asked for was from an old epoch, so this page starts the whole feed again. [after] is
 * set when the page ended inside the change number that follows [through], which holds more records than a page
 * takes: the last of its records read, for the next page to go on from.
 */
data class SyncPage(val records: List<SyncRecord>, val through: Long, val more: Boolean, val reset: Boolean, val after: SyncPlace? = null)

/** A record's place among the records of one change number, which are read in the order of table, then uid. */
data class SyncPlace(val table: String, val uid: String) : Comparable<SyncPlace> {
  override fun compareTo(other: SyncPlace): Int = compareValuesBy(this, other, { it.table }, { it.uid })
}

/**
 * What one merge did: how many records it took in, the table/uid of each row in the user's own tables it inserted,
 * changed or deleted, and why nothing was merged ("clocks"), or null.
 */
data class SyncMergeResult(val merged: Int, val written: List<String>, val refused: String?)
