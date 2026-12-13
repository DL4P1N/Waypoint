package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A list of the user's own, such as Packing, with the PC's columns. Shopping isn't a row here: it's the open
 * Shopping items, as on the PC. A deleted list is only archived, so its entries stay and naming it again brings it
 * back. Position is the order it was dragged or moved into; null (never moved, such as a new list) comes after, by name.
 */
@Entity(tableName = "lists", indices = [Index(value = ["name"], unique = true), Index(value = ["uid"], unique = true)])
data class ListEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(collate = ColumnInfo.NOCASE) val name: String,
  @ColumnInfo(name = "created_at") val createdAt: String,
  @ColumnInfo(name = "archived_at") val archivedAt: String? = null,
  val position: Int? = null,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/**
 * One thing on a list of the user's own, with the PC's columns. Taking it off only sets removed_at, so Undo can put
 * it back where it was. Position is the phone's own order for a list's entries; null comes after, in the order
 * added.
 */
@Entity(tableName = "list_entries", indices = [Index("list_id"), Index(value = ["uid"], unique = true)])
data class ListEntryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "list_id") val listId: Long,
  val text: String,
  val done: Boolean = false,
  @ColumnInfo(name = "done_at") val doneAt: String? = null,
  @ColumnInfo(name = "added_at") val addedAt: String,
  @ColumnInfo(name = "removed_at") val removedAt: String? = null,
  val position: Int? = null,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** An open Shopping item, read as a list entry. */
data class ShoppingRow(val id: Long, val title: String)

/** A list entry with its list's name, as the Lists page reads them. */
data class EntryRow(
  val id: Long,
  @ColumnInfo(name = "list_name") val listName: String,
  val text: String,
  val done: Boolean,
)
