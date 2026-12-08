package io.github.dl4p1n.waypoint.data.cards

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/*
 * Short-lived card state, kept on the phone only. Neither table is synced: a card that's showing and an item held
 * for "after this" are about this phone and last a day at most.
 */

/**
 * A reminder card that's up, one per item, as its notification is. A card with Start is looked at once after half an
 * hour (see AfterThis), and Held is set then so it's only looked at once.
 */
@Entity(tableName = "reminder_cards")
data class ReminderCardEntity(
  @PrimaryKey @ColumnInfo(name = "item_id") val itemId: Long,
  @ColumnInfo(name = "shown_at") val shownAt: String,
  val startable: Boolean,
  val held: Boolean = false,
)

/** An item held by "after this". Only the newest is ever kept. */
@Entity(tableName = "after_this")
data class AfterThisEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "item_id") val itemId: Long,
  @ColumnInfo(name = "held_at") val heldAt: String,
)

@Dao
interface CardDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun shown(card: ReminderCardEntity)

  @Query("DELETE FROM reminder_cards WHERE item_id IN (:itemIds)") suspend fun closed(itemIds: List<Long>)

  /** Cards with Start still up and not yet looked at, shown at or before the cutoff. */
  @Query("SELECT * FROM reminder_cards WHERE startable = 1 AND held = 0 AND shown_at <= :cutoff ORDER BY shown_at")
  suspend fun unanswered(cutoff: String): List<ReminderCardEntity>

  @Query("UPDATE reminder_cards SET held = 1 WHERE item_id = :itemId AND held = 0") suspend fun markHeld(itemId: Long): Int

  /** When the next card with Start should be looked at, before the half hour is added. */
  @Query("SELECT MIN(shown_at) FROM reminder_cards WHERE startable = 1 AND held = 0") suspend fun nextShown(): String?

  /** Keeps one hold: a newer one replaces it, and an older one never pushes out a newer one. */
  @Query("DELETE FROM after_this WHERE held_at <= :at OR item_id = :itemId") suspend fun dropOlder(itemId: Long, at: String)

  @Query("SELECT COUNT(*) > 0 FROM after_this WHERE held_at > :at") suspend fun hasNewer(at: String): Boolean

  @Insert suspend fun hold(entry: AfterThisEntity)

  @Query("DELETE FROM after_this WHERE held_at < :expired") suspend fun expire(expired: String)

  @Query("SELECT * FROM after_this ORDER BY held_at DESC, id DESC LIMIT 1") suspend fun newestHold(): AfterThisEntity?

  @Query("DELETE FROM after_this") suspend fun clearHolds()

  /** A swiped-away card waiting to come back once. Answering the card in the app means it doesn't need to. */
  @Query("DELETE FROM reminders WHERE item_id = :itemId AND came_back = 1") suspend fun dropComeBack(itemId: Long)

  /** The item was dealt with some other way, so its hold goes and its card won't hold it later. */
  @Query("DELETE FROM after_this WHERE item_id = :itemId") suspend fun dropHold(itemId: Long)
}
