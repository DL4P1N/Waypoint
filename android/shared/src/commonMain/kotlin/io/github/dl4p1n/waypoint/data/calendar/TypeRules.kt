package io.github.dl4p1n.waypoint.data.calendar

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.TypeRule
import io.github.dl4p1n.waypoint.core.calendar.TypeRuleScope
import io.github.dl4p1n.waypoint.data.Synced
import kotlinx.coroutines.flow.Flow

/**
 * A correction to a calendar's event types (docs/design/general-calendar-plan.md 3.4), with the PC's columns: every
 * occurrence of one series (scope "series", key the event's own UID) or every series with one title stem (scope
 * "title", key the stem) is [type], hidden, or reminded [remindBefore] minutes before. [title] is what the user saw,
 * for the Hidden list. A rule with [removedAt] set is ignored. It syncs, and two devices correcting the same series
 * join into one rule.
 */
@Entity(
  tableName = "calendar_type_rules",
  indices = [Index(value = ["uid"], unique = true), Index(value = ["calendar_id", "scope", "key"], unique = true)],
)
data class TypeRuleEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "calendar_id") val calendarId: Long,
  val scope: String,
  val key: String,
  /** An EventType name, or null when the rule only hides or sets a reminder. */
  val type: String? = null,
  @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
  @ColumnInfo(name = "remind_before") val remindBefore: Int? = null,
  val title: String? = null,
  /** Local wall time, as the PC writes moments. */
  @ColumnInfo(name = "created_at") val createdAt: String,
  @ColumnInfo(name = "removed_at") val removedAt: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  val live: Boolean get() = removedAt == null

  /** The rule as the guesser reads it, or null when its scope or type can't be read here. */
  fun toRule(): TypeRule? {
    val scope = when (scope) {
      SERIES -> TypeRuleScope.Series
      TITLE -> TypeRuleScope.Title
      else -> return null
    }
    val type = type?.let { name -> EventType.entries.firstOrNull { it.name == name } ?: return null }
    return TypeRule(scope, key, type, hidden, remindBefore)
  }

  companion object {
    const val SERIES = "series"
    const val TITLE = "title"

    fun scopeOf(scope: TypeRuleScope) = if (scope == TypeRuleScope.Series) SERIES else TITLE
  }
}

@Dao
interface TypeRuleDao {
  @Query("SELECT * FROM calendar_type_rules WHERE calendar_id = :calendarId AND removed_at IS NULL ORDER BY id") suspend fun liveFor(calendarId: Long): List<TypeRuleEntity>

  @Query("SELECT * FROM calendar_type_rules WHERE calendar_id = :calendarId AND scope = :scope AND `key` = :key")
  suspend fun find(calendarId: Long, scope: String, key: String): TypeRuleEntity?

  @Query("SELECT * FROM calendar_type_rules WHERE id = :id") suspend fun find(id: Long): TypeRuleEntity?

  @Query("SELECT * FROM calendar_type_rules WHERE uid = :uid") suspend fun findByUid(uid: String): TypeRuleEntity?

  @Query(
    "SELECT r.* FROM calendar_type_rules r JOIN calendars c ON c.id = r.calendar_id " +
      "WHERE r.removed_at IS NULL AND r.hidden = 1 AND c.removed_at IS NULL ORDER BY c.position, c.id, r.id"
  )
  fun observeHidden(): Flow<List<TypeRuleEntity>>

  @Insert suspend fun insert(rule: TypeRuleEntity): Long

  @Update suspend fun update(rule: TypeRuleEntity)

  @Query("DELETE FROM calendar_type_rules WHERE id = :id") suspend fun delete(id: Long)
}
