package io.github.dl4p1n.waypoint.alarms

import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.notify.MissedReminders
import io.github.dl4p1n.waypoint.notify.MissedSplit
import io.github.dl4p1n.waypoint.notify.NotificationsOff
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime

/** What a round of due reminders does. The app's is WaypointApp's; tests keep a list. */
interface ReminderWork {
  /** Settles every reminder that's due and returns them, to be shown. */
  suspend fun takeDue(): List<FiredReminder>

  /** Moves on repeating items whose early reminder was shown and whose day is over. */
  suspend fun moveOnMissed()

  /** One that gets a card now. */
  suspend fun shown(fired: FiredReminder)

  /** Shows them, asking a paired PC first. */
  suspend fun deliver(fired: List<FiredReminder>, now: LocalDateTime)

  /** Checks on the ones the PC took. */
  suspend fun checkHandedOver(now: LocalDateTime)

  /** One quiet note for those that came while notifications were off. */
  suspend fun note(missed: List<FiredReminder>)
}

/**
 * One look at the reminders that are due. While they can't be shown they're left as they are, so none is used up
 * unseen; once they can, the ones held come back as [MissedReminders] says.
 */
class ReminderRound(private val canShow: () -> Boolean, private val off: NotificationsOff, private val now: () -> LocalDateTime, private val work: ReminderWork) {
  /** Returns whether reminders can be shown. */
  suspend fun run(): Boolean {
    val on = canShow()
    off.look(on, now().toKotlinLocalDateTime())
    if (!on) {
      work.moveOnMissed()
      return false
    }
    val (cards, note) = split(work.takeDue(), now())
    cards.forEach { work.shown(it) }
    if (note.isNotEmpty()) work.note(note)
    work.deliver(cards, now())
    work.checkHandedOver(now())
    return true
  }

  /** What gets a card now, and what's only in the note. A reminder that's simply due now always gets its card. */
  fun split(fired: List<FiredReminder>, at: LocalDateTime): MissedSplit<FiredReminder> {
    val (held, onTime) = fired.partition { off.held(it.reminder.at.toKotlinLocalDateTime()) }
    val split = MissedReminders.split(held, at.toKotlinLocalDateTime(), { it.reminder.at.toKotlinLocalDateTime() }, { Doses.isDose(it.item) && it.dueOn == at.toLocalDate() })
    return MissedSplit(split.cards + onTime, split.note)
  }

  companion object {
    /** When to wake next. While reminders can't be shown, one that's held doesn't set an alarm that would go off at once, over and over. */
    fun nextWake(times: List<LocalDateTime?>, canShow: Boolean, now: LocalDateTime): LocalDateTime? =
      times.filterNotNull().filter { canShow || it > now }.minOrNull()
  }
}
