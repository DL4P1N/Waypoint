package io.github.dl4p1n.waypoint.data.cards

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.doses.DoseAnswer
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlinx.datetime.toKotlinLocalDateTime
import io.github.dl4p1n.waypoint.core.cards.AfterThis
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardPlan
import io.github.dl4p1n.waypoint.core.cards.CardRules
import io.github.dl4p1n.waypoint.core.cards.TransitionAssist
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.suggest.ReminderAnswer
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.ReminderSync
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.session.SessionReply
import io.github.dl4p1n.waypoint.data.session.SessionRepository
import io.github.dl4p1n.waypoint.data.suggest.SuggestionMemory
import io.github.dl4p1n.waypoint.data.suggest.SuggestionStore
import io.github.dl4p1n.waypoint.data.toItem
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Which reminder a card is about, as its notification carries it. FollowUp is the card 10 more minutes or Not now
 * brought back, CameBack the one that came back after a swipe, and DueOn the date it was for.
 */
data class CardRef(
  val itemId: Long,
  val reminderId: Long?,
  val message: String?,
  val followUp: Boolean,
  val cameBack: Boolean,
  val dueOn: LocalDate?,
) {
  companion object {
    fun of(fired: FiredReminder) =
      CardRef(fired.item.id, fired.reminder.id, fired.reminder.message, fired.reminder.followUp, fired.reminder.cameBack, fired.dueOn)
  }
}

/**
 * What a reminder card's buttons do, ported from the PC's App.ReminderCards, UnansweredCard and ReminderCardHold.
 * By the time a card shows, its reminder has already been settled (see TodoRepository.fireDue), so the buttons only
 * add what comes next. Every answer closes the card and drops any "after this" hold on its item.
 */
class CardRepository(
  private val db: WaypointDatabase,
  private val clock: Now,
  private val todo: TodoRepository,
  private val sessions: SessionRepository,
  var sync: ReminderSync = ReminderSync.None,
  /** Hears each card answered here, so a reminder the PC was showing isn't checked on or rung again. */
  private val answered: suspend (Long) -> Unit = {},
  /** Took it, Not now and Skip on a dose's card. */
  private val doses: DoseRepository = DoseRepository(db, clock),
  /** Follow up and Still waiting on a waiting-on nudge. */
  private val waits: WaitingStore = WaitingStore(db, { clock.now().toKotlinLocalDateTime() }),
) {
  private val cards = db.cards()
  private val reminders = db.reminders()

  /** What the suggestion remembers: how a card with Start was answered, as the PC keeps it. */
  var suggestion: SuggestionStore = SuggestionStore(db.suggestion(), SuggestionMemory.InMemory())

  fun now(): LocalDateTime = clock.now()

  /** A card went up. One with Start is looked at again after half an hour. */
  suspend fun shown(fired: FiredReminder) {
    val waiting = waits.find(fired.item.id) != null
    cards.shown(ReminderCardEntity(fired.item.id, Formats.storeMoment(clock.now())!!, CardRules.mayHold(fired.item, waiting)))
  }

  /** The card for a reminder, or null when its item is done or gone, so there's nothing left to answer. */
  suspend fun plan(card: CardRef): Pair<Item, CardPlan>? {
    val item = openItem(card.itemId) ?: return null
    val now = clock.now()
    val waiting = waits.find(item.id) != null
    return item to CardRules.plan(item, card.message, card.followUp, card.dueOn, now.toLocalDate(), sessions.lastSpotSaved(), now, waiting)
  }

  /** The wait a nudge's card is about, for Follow up's draft, or null. */
  suspend fun waitingFor(itemId: Long): Waiting? = waits.find(itemId)

  /** One of the card's buttons other than Start. Returns what to say, or null to say nothing. */
  suspend fun answer(card: CardRef, button: CardButton): String? {
    val now = clock.now()
    close(card.itemId)
    // A dose's card works on the day it was for, whatever happened elsewhere since.
    val dose = openItem(card.itemId)?.takeIf { CardRules.isDoseCard(it, card.dueOn) }
    val doseDay = dose?.let { card.dueOn ?: it.dueDate }
    val reply =
      when (button) {
        CardButton.TookIt ->
          if (doseDay != null) doses.answer(card.itemId, doseDay, DoseAnswer.Took, card.followUp) else todo.doneFromNotification(card.itemId, card.dueOn)
        CardButton.Done -> todo.doneFromNotification(card.itemId, card.dueOn)
        CardButton.NotNow ->
          if (doseDay != null) doses.answer(card.itemId, doseDay, DoseAnswer.NotNow, card.followUp)
          else {
            openItem(card.itemId)?.let { suggestion.answered(it, ReminderAnswer.NotNow, now) }
            todo.notNow(card.itemId, card.reminderId, card.dueOn)
          }
        CardButton.GotIt -> null
        CardButton.Skip ->
          if (doseDay != null) doses.answer(card.itemId, doseDay, DoseAnswer.Skip, card.followUp) else openItem(card.itemId)?.let { CardRules.skipReply(it.title) }
        CardButton.StillWaiting -> waits.stillWaiting(card.itemId, null)
        // The draft itself is copied by the card, which can open the mail app; nothing is sent.
        CardButton.FollowUp ->
          waits.find(card.itemId)?.let {
            waits.followedUp(it.itemId)
            WaitingOn.copied(it.who)
          }
        CardButton.MoreTime ->
          db.withTransaction {
            val item = openItem(card.itemId) ?: return@withTransaction null
            reminders.insert(
              ReminderEntity(
                itemId = item.id,
                remindAt = Formats.storeMoment(TransitionAssist.followUpAt(now))!!,
                message = card.message,
                followUp = true,
                dueOn = Formats.storeDate(card.dueOn),
              )
            )
            CardRules.moreTimeReply(item.title)
          }
        CardButton.Start -> return start(card).text
      }
    sync.rearm()
    return reply
  }

  /** Start on the card: the card is answered and a session starts on its item. */
  suspend fun start(card: CardRef): SessionReply {
    close(card.itemId)
    openItem(card.itemId)?.let { suggestion.answered(it, ReminderAnswer.Started, clock.now()) }
    return sessions.start(card.itemId, tinyStep = false, method = Activation.REMINDER_METHOD)
  }

  /**
   * The card was swiped away without an answer. It comes back once, after the snooze time, unless something answers
   * it first. The one that came back, swiped away too, doesn't come back again. Closing it also ends its wait for
   * "after this".
   */
  suspend fun dismissed(card: CardRef) {
    val now = clock.now()
    db.withTransaction {
      cards.closed(listOf(card.itemId))
      cards.dropHold(card.itemId)
      val item = openItem(card.itemId) ?: return@withTransaction
      if (!CardRules.comesBack(item, card.cameBack)) return@withTransaction
      reminders.insert(
        ReminderEntity(
          itemId = item.id,
          remindAt = Formats.storeMoment(CardRules.comeBackAt(item, now))!!,
          message = card.message,
          followUp = card.followUp,
          cameBack = true,
          dueOn = Formats.storeDate(card.dueOn),
        )
      )
    }
    sync.rearm()
  }

  /**
   * This didn't help on a card: it isn't held for after this. The card is still up, and closing it without a button
   * is treated like any other card closed that way.
   */
  suspend fun didntHelp(itemId: Long) {
    db.withTransaction {
      cards.markHeld(itemId)
      cards.dropHold(itemId)
    }
  }

  /** The cards were taken down because their items were finished, deleted or changed elsewhere. */
  suspend fun closed(itemIds: Collection<Long>) {
    if (itemIds.isNotEmpty()) cards.closed(itemIds.toList())
  }

  /**
   * Cards with Start left up for half an hour hold their item once, dated from when the card showed, unless it was
   * started some other way since. Returns how many were held.
   */
  suspend fun holdUnanswered(): Int {
    val now = clock.now()
    return db.withTransaction {
      var held = 0
      for (card in cards.unanswered(Formats.storeMoment(now.minus(AfterThis.UNANSWERED))!!)) {
        if (cards.markHeld(card.itemId) != 1) continue
        val shownAt = Formats.readMoment(card.shownAt)!!
        val item = openItem(card.itemId) ?: continue
        if (AfterThis.tooOld(shownAt, now) || !CardRules.canStart(item) || sessions.workedOnSince(item.id, shownAt)) continue
        hold(item.id, shownAt)
        held++
      }
      held
    }
  }

  /** Holds an item for after this. Only the newest is kept, and an older one never pushes out a newer one. */
  suspend fun hold(itemId: Long, at: LocalDateTime) {
    val stamp = Formats.storeMoment(at)!!
    db.withTransaction {
      cards.dropOlder(itemId, stamp)
      if (!cards.hasNewer(stamp)) cards.hold(AfterThisEntity(itemId = itemId, heldAt = stamp))
    }
  }

  /**
   * The one held item, taken off so it's shown once. Holds past a day are dropped, and so is one whose item was
   * finished or is being worked on now.
   */
  suspend fun takeAfterThis(): Item? {
    val now = clock.now()
    val working = sessions.active()?.itemId
    return db.withTransaction {
      cards.expire(Formats.storeMoment(now.minus(AfterThis.KEPT))!!)
      val newest = cards.newestHold() ?: return@withTransaction null
      cards.clearHolds()
      val heldAt = Formats.readMoment(newest.heldAt)!!
      openItem(newest.itemId)?.takeIf { CardRules.canStart(it) && it.id != working && !sessions.workedOnSince(it.id, heldAt) }
    }
  }

  /** When the next card with Start should be looked at, for the alarm. */
  suspend fun nextCheckAt(): LocalDateTime? = Formats.readMoment(cards.nextShown())?.let(AfterThis::checkAt)

  private suspend fun close(itemId: Long) {
    db.withTransaction {
      cards.closed(listOf(itemId))
      cards.dropHold(itemId)
      cards.dropComeBack(itemId)
    }
    answered(itemId)
  }

  private suspend fun openItem(id: Long): Item? = db.items().find(id)?.toItem()?.takeIf { !it.done && !it.canceled }
}
