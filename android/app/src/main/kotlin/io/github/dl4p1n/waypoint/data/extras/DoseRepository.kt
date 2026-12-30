package io.github.dl4p1n.waypoint.data.extras

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.ReminderSync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.doses.DoseAnswer
import io.github.dl4p1n.waypoint.doses.DoseReply
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.doses.DoseTaken
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.doses.PendingDoseAsks
import io.github.dl4p1n.waypoint.data.toItem
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime

/**
 * Doses on Android: the shared [DoseStore], which has the rules the iPhone runs too, with the alarms set again and an
 * answered dose's notification taken down after each change. These only convert java.time.
 */
class DoseRepository(db: WaypointDatabase, private val clock: Now, var sync: ReminderSync = ReminderSync.None, prefs: KeyValues = MemoryKeyValues()) {
  private val store = DoseStore(db, { clock.now().toKotlinLocalDateTime() })

  /** The days still to ask about that this phone saw coming, kept between its alarms. */
  private val asks = PendingDoseAsks(prefs)

  /** Mark as a dose, or Not a dose. Returns what to say, the PC's words. */
  suspend fun setDose(itemId: Long, dose: Boolean): String {
    val said = store.setDose(itemId, dose)
    if (said != Doses.ONLY_REPEATING) sync.rearm()
    return said
  }

  /** Took it from To do, the row's box or its menu: it counts for the dose's day, and only once. Null when it isn't a dose. */
  suspend fun take(itemId: Long): DoseReply? = store.take(itemId).also { afterChange(itemId) }

  /** An answer on a dose's card, for the day the card was for. [followUp] is set on the card Not now brought back. */
  suspend fun answer(itemId: Long, dueOn: LocalDate, answer: DoseAnswer, followUp: Boolean): String =
    store.answer(itemId, dueOn.toKotlinLocalDate(), answer, followUp).also { afterChange(itemId) }

  /** The answer to "did I take my meds?" typed in the box, or null when it isn't one about a dose. */
  suspend fun reply(text: String): String? = store.reply(text)

  /**
   * Every open dose whose day is over moves on, by the rule the iPhone uses too ([DoseStore.catchUp]): each day that
   * went by is kept as Past, and a day another device already marked taken isn't asked about again. Its card goes
   * with the others whose day is settled (ReminderHandOff.dropSettled), which looks at the day each card is for, so
   * one that's up for another day of the same dose stays. Returns whether any moved.
   */
  suspend fun catchUp(): Boolean {
    val caught = store.catchUp()
    asks.note(store.stillToAsk(), clock.now().toKotlinLocalDateTime())
    sync.rearm()
    return caught.moved.isNotEmpty()
  }

  /**
   * The cards for days still to ask about here whose time has come ([DoseStore.stillToAsk]): another device's midnight
   * moved the dose on while the day isn't over on this phone, so no reminder of its own is left to ring. Each comes
   * once, for its own day, and goes with the due reminders.
   */
  suspend fun takeDueAsks(): List<FiredReminder> =
    asks.take(store.stillToAsk(), clock.now().toKotlinLocalDateTime()).map {
      FiredReminder(it.item.toItem(), StoredReminder(0, it.item.id, it.at.toJavaLocalDateTime()), it.day.toJavaLocalDate())
    }

  /** When the next of those is, for the alarm, or null when none is waiting. */
  fun nextAskAt(): LocalDateTime? = asks.nextAt()?.toJavaLocalDateTime()

  /** Whether a card for [day] of this dose has nothing left to answer ([DoseStore.cardSettled]). */
  suspend fun cardSettled(itemId: Long, day: LocalDate): Boolean = store.cardSettled(itemId, day.toKotlinLocalDate())

  /** When the day of an open dose is over, so the alarm wakes to move it on, or null when none is waiting for that. */
  suspend fun nextMoveOnAt(): LocalDateTime? = store.nextMoveOnAt()?.toJavaLocalDateTime()

  /** The times kept for one dose, newest first, for its log. */
  suspend fun taken(itemId: Long): List<DoseTaken> = store.taken(itemId)

  private suspend fun afterChange(itemId: Long) {
    sync.clear(listOf(itemId))
    sync.rearm()
  }
}

/** The shared Doses rules on the Android app's Item. */
fun Doses.isDose(item: Item): Boolean = isDose(item.dose, item.recurrence != null)

fun Doses.canMark(item: Item): Boolean = canMark(item.done, item.recurrence != null, item.parentItemId != null)
