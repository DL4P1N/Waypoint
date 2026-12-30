package io.github.dl4p1n.waypoint.waiting

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.extras.WaitingOnEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * Waiting on someone on the shared database, for a phone that uses the shared code (the iPhone so far). It writes
 * exactly what the Android app's WaitingRepository writes, ported from the PC's WaypointDatabase.Waiting: the wait is
 * a waiting_on row beside an ordinary task, so the task keeps its search, reminders and history, and finishing it is
 * the same Done as anything else. The one nudge is an ordinary reminder of the item, at 10 AM on the follow-up day.
 * Nothing here reads or sends email.
 *
 * [clock] is the phone's local time. [onRemindersChanged] runs after each change to the nudges, so the phone can set
 * its notifications again (the Android app's ReminderSync.rearm).
 */
class WaitingStore(
  private val db: WaypointDatabase,
  private val clock: () -> LocalDateTime,
  private val onRemindersChanged: suspend () -> Unit = {},
) {
  private val waits = db.waiting()
  private val items = db.items()
  private val reminders = db.reminders()

  /** Every open item that's waiting, by item id, as To do's rows and the Waiting on filter read it. */
  fun observe(): Flow<Map<Long, Waiting>> = waits.observe().map { rows -> rows.associate { it.wait.itemId to it.toWaiting() } }

  /** Every open wait, soonest follow-up first, for a Waiting on list. */
  fun observeList(): Flow<List<Waiting>> = waits.observe().map { rows -> rows.map { it.toWaiting() } }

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
    val now = clock()
    val problem =
      write {
        val item = items.find(itemId)?.takeIf { !it.done && !it.canceled } ?: return@write WaitingOn.ONLY_OPEN
        val day = WaitingOn.followUpOr(followUp, now.date)
        val address = email?.trim()?.takeIf { it.isNotEmpty() }
        val old = waits.find(itemId)
        val oldWait = old?.toWaiting(item.title)
        val stored =
          if (old == null) {
            // A listed task is what the wait is about when its title doesn't say, as in "Refund for the headphones".
            val topic = WaitingOn.topicOf(item.title) ?: item.title
            val made =
              WaitingOnEntity(itemId = itemId, who = name, topic = topic, since = StoredForms.storeMoment(now)!!, followUpOn = day.toString(), email = address)
            waits.insert(made)
            made
          } else {
            old.copy(who = name, followUpOn = day.toString(), email = address ?: old.email, repliedAt = null, replyFrom = null, replySubject = null).also {
              waits.update(it)
            }
          }
        planNudge(oldWait, stored.toWaiting(item.title))
        null
      }
    onRemindersChanged()
    return problem
  }

  /** "Still waiting": checks back again later, with one new nudge then. A reply that didn't settle it is let go. */
  suspend fun stillWaiting(itemId: Long?, until: LocalDate?): String {
    val today = clock().date
    val reply =
      write {
        val waiting = (if (itemId != null) find(itemId) else latestDue(today)) ?: return@write WaitingOn.NOBODY
        val day = WaitingOn.followUpOr(until, today)
        val row = waits.find(waiting.itemId) ?: return@write WaitingOn.NOBODY
        val moved = row.copy(followUpOn = day.toString(), repliedAt = null, replyFrom = null, replySubject = null)
        waits.update(moved)
        planNudge(waiting, moved.toWaiting(waiting.title))
        WaitingOn.stillWaiting(waiting.who, day, today)
      }
    onRemindersChanged()
    return reply
  }

  /** No longer waiting, but still something to do. The task stays and its nudge goes. Returns the wait that ended. */
  suspend fun stop(itemId: Long): Waiting? {
    val stopped =
      write {
        val waiting = find(itemId) ?: return@write null
        dropNudge(waiting)
        waits.delete(itemId)
        waiting
      }
    onRemindersChanged()
    return stopped
  }

  /** The short replies to a nudge typed in the box. Null when the word isn't one, or nothing's waiting for it to answer. */
  suspend fun applyWord(text: String): String? {
    val word = WaitingOn.parseWord(text) ?: return null
    val waiting = latestDue(clock().date) ?: return null
    return when (word) {
      WaitingWord.StillWaiting -> stillWaiting(waiting.itemId, null)
      WaitingWord.Draft -> {
        followedUp(waiting.itemId)
        WaitingOn.draftReply(waiting)
      }
    }
  }

  /**
   * The user took a follow-up to send after the PC saw that someone wrote back, so the one planned for later would ask
   * the same again, and goes. Any other wait keeps its reminder. The PC's FollowedUp.
   */
  suspend fun followedUp(itemId: Long) {
    val dropped =
      write {
        val waiting = find(itemId)?.takeIf { it.repliedAt != null } ?: return@write false
        val planned = reminders.forItem(itemId).filter { it.message == WaitingOn.nudgeMessage(waiting) }
        planned.forEach { reminders.delete(it.id) }
        planned.isNotEmpty()
      }
    if (dropped) onRemindersChanged()
  }

  /** The wait whose nudge came most recently, which is the one a short reply is about. */
  private suspend fun latestDue(today: LocalDate): Waiting? =
    open().filter { it.isDue(today) }.maxByOrNull { it.repliedAt ?: WaitingOn.nudgeAt(it.followUpOn) }

  /** Only ever one nudge per wait, so a new one replaces the last. */
  private suspend fun planNudge(old: Waiting?, waiting: Waiting) {
    old?.let { dropNudge(it) }
    reminders.insert(
      ReminderEntity(itemId = waiting.itemId, remindAt = StoredForms.storeMoment(WaitingOn.nudgeAt(waiting.followUpOn))!!, message = WaitingOn.nudgeMessage(waiting))
    )
  }

  /**
   * The PC keeps which reminder is the nudge to itself, so here it's the reminder that says the nudge's words (or,
   * once the PC saw their reply, the words saying so).
   */
  private suspend fun dropNudge(waiting: Waiting) {
    val words = setOf(WaitingOn.nudgeMessage(waiting), WaitingOn.replyMessage(waiting.who, waiting.replySubject))
    reminders.forItem(waiting.itemId).filter { it.message in words }.forEach { reminders.delete(it.id) }
  }

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }
}
