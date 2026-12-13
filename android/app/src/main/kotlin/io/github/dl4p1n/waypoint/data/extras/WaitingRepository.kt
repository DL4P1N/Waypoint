package io.github.dl4p1n.waypoint.data.extras

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Waiting
import io.github.dl4p1n.waypoint.core.WaitingOn
import io.github.dl4p1n.waypoint.core.WaitingWord
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.ReminderSync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.toItem
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Waiting on someone, ported from the PC's WaypointDatabase.Waiting. The wait is a row beside an ordinary task, so
 * the task keeps its search, reminders and history, and finishing it is the same Done as anything else. The one nudge
 * is an ordinary reminder of the item, at 10 AM on the follow-up day. Nothing here reads or sends email.
 */
class WaitingRepository(private val db: WaypointDatabase, private val clock: Now, var sync: ReminderSync = ReminderSync.None) {
  private val waits = db.waiting()
  private val items = db.items()
  private val reminders = db.reminders()

  /** Every open item that's waiting, by item id. */
  fun observe(): Flow<Map<Long, Waiting>> = waits.observe().map { rows -> rows.associate { it.wait.itemId to it.toWaiting() } }

  suspend fun open(): List<Waiting> = waits.open().map { it.toWaiting() }

  /** The wait an open item has, or null. */
  suspend fun find(itemId: Long): Waiting? = open().firstOrNull { it.itemId == itemId }

  /** The ids of these items that are waiting, so their cards offer Follow up and Still waiting. */
  suspend fun waitingAmong(itemIds: Collection<Long>): Set<Long> = open().map { it.itemId }.filter { it in itemIds }.toSet()

  /**
   * The row menu's Waiting on someone... for an item that's already listed. Only the user's own open items can wait.
   * With no date given, it checks back in a few days. Returns what's wrong, or null once it's saved.
   */
  suspend fun mark(itemId: Long, who: String, followUp: LocalDate?, email: String?): String? {
    val name = who.trim()
    if (name.isEmpty()) return WaitingOn.SAY_WHO
    val now = clock.now()
    val problem =
      db.withTransaction {
        val item = items.find(itemId)?.toItem()?.takeIf { !it.done && !it.canceled } ?: return@withTransaction WaitingOn.ONLY_OPEN
        val day = WaitingOn.followUpOr(followUp, now.toLocalDate())
        val address = email?.trim()?.takeIf { it.isNotEmpty() }
        val old = waits.find(itemId)
        val oldWait = old?.toWaiting(item.title)
        val stored =
          if (old == null) {
            // A listed task is what the wait is about when its title doesn't say, as in "Refund for the headphones".
            val topic = WaitingOn.topicOf(item.title) ?: item.title
            val made = WaitingOnEntity(itemId = itemId, who = name, topic = topic, since = Formats.storeMoment(now)!!, followUpOn = day.toString(), email = address)
            waits.insert(made)
            made
          } else {
            old.copy(who = name, followUpOn = day.toString(), email = address ?: old.email, repliedAt = null, replyFrom = null, replySubject = null).also { waits.update(it) }
          }
        planNudge(oldWait, stored.toWaiting(item.title))
        null
      }
    sync.rearm()
    return problem
  }

  /** "Still waiting": checks back again later, with one new nudge then. A reply that didn't settle it is let go. */
  suspend fun stillWaiting(itemId: Long?, until: LocalDate?): String {
    val now = clock.now()
    val today = now.toLocalDate()
    val reply =
      db.withTransaction {
        val waiting = (if (itemId != null) find(itemId) else latestDue(today)) ?: return@withTransaction WaitingOn.NOBODY
        val day = WaitingOn.followUpOr(until, today)
        val row = waits.find(waiting.itemId) ?: return@withTransaction WaitingOn.NOBODY
        val moved = row.copy(followUpOn = day.toString(), repliedAt = null, replyFrom = null, replySubject = null)
        waits.update(moved)
        planNudge(waiting, moved.toWaiting(waiting.title))
        WaitingOn.stillWaiting(waiting.who, day, today)
      }
    sync.rearm()
    return reply
  }

  /** No longer waiting, but still something to do. The task stays and its nudge goes. Returns the wait that ended. */
  suspend fun stop(itemId: Long): Waiting? {
    val stopped =
      db.withTransaction {
        val waiting = find(itemId) ?: return@withTransaction null
        dropNudge(waiting)
        waits.delete(itemId)
        waiting
      }
    sync.rearm()
    return stopped
  }

  /** The short replies to a nudge typed in the box. Null when the word isn't one, or nothing's waiting for it to answer. */
  suspend fun applyWord(text: String): String? {
    val word = WaitingOn.parseWord(text) ?: return null
    val waiting = latestDue(clock.now().toLocalDate()) ?: return null
    return when (word) {
      WaitingWord.StillWaiting -> stillWaiting(waiting.itemId, null)
      WaitingWord.Draft -> WaitingOn.draftReply(waiting)
    }
  }

  /** The wait whose nudge came most recently, which is the one a short reply is about. */
  private suspend fun latestDue(today: LocalDate): Waiting? =
    open().filter { it.isDue(today) }.maxByOrNull { it.repliedAt ?: WaitingOn.nudgeAt(it.followUpOn) }

  /** Only ever one nudge per wait, so a new one replaces the last. */
  private suspend fun planNudge(old: Waiting?, waiting: Waiting) {
    old?.let { dropNudge(it) }
    reminders.insert(ReminderEntity(itemId = waiting.itemId, remindAt = Formats.storeMoment(WaitingOn.nudgeAt(waiting.followUpOn))!!, message = WaitingOn.nudgeMessage(waiting)))
  }

  /**
   * The PC keeps which reminder is the nudge to itself, so here it's the reminder that says the nudge's words (or,
   * once the PC saw their reply, the words saying so).
   */
  private suspend fun dropNudge(waiting: Waiting) {
    val words = setOf(WaitingOn.nudgeMessage(waiting), WaitingOn.replyMessage(waiting.who, waiting.replySubject))
    reminders.forItem(waiting.itemId).filter { it.message in words }.forEach { reminders.delete(it.id) }
  }
}
