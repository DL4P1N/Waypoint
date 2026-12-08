package io.github.dl4p1n.waypoint.core.cards

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ReminderCards
import io.github.dl4p1n.waypoint.core.ReminderPlan
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The words on card buttons, the same as the PC's CardLabels. Every card keeps one order: the main action first, then
 * the one that brings it back later, then Skip, which means nothing more to come.
 */
object CardLabels {
  const val START = "Start"
  const val DONE = "Done"
  const val GOT_IT = "Got it"
  const val NOT_NOW = "Not now"

  /** The one follow-up on a reminder that can be started. It matches [TransitionAssist.FOLLOW_UP_MINUTES]. */
  const val MORE_TIME = "10 more minutes"
  const val SKIP = "Skip"

  /** The session card's buttons. End stops it without marking anything done, and Pause keeps the place. */
  const val DID_IT = "Did it"
  const val SMALLER = "Make it smaller"
  const val PAUSE = "Pause"
  const val END = "End"
  const val TRIAL = "Try 2 minutes"
  const val SAVE_SPOT = "Save my spot"
}

/**
 * The PC's Transition Assist: a reminder that can be started offers Start, 10 more minutes and Skip. The extra
 * minutes come back once, and the follow-up only offers Start and Skip, so it can never turn into a chain.
 */
object TransitionAssist {
  const val FOLLOW_UP_MINUTES = 10
  const val SAVE_SPOT_LABEL = "Save my spot first"

  /** A spot saved this recently counts as saved, so it isn't offered again. */
  val RECENT_SPOT: Duration = Duration.ofHours(1)

  /** Reminders the user set to keep reminding keep their own rhythm, and things that can't be started keep theirs. */
  fun applies(item: Item): Boolean = item.repeatMinutes == null && CardRules.cardOffersStart(item)

  /** Only the first reminder offers more time. The follow-up is the last one. */
  fun offersMoreTime(item: Item, followUp: Boolean): Boolean = applies(item) && !followUp

  /** Offered only when no spot was saved in the last hour, so there's never a second form to fill in. */
  fun offersSaveSpot(lastSaved: LocalDateTime?, now: LocalDateTime): Boolean =
    lastSaved == null || Duration.between(lastSaved, now) > RECENT_SPOT

  fun followUpAt(now: LocalDateTime): LocalDateTime = now.plusMinutes(FOLLOW_UP_MINUTES.toLong())
}

/** A button on a reminder card. */
enum class CardButton(val label: String) {
  Start(CardLabels.START),
  Done(CardLabels.DONE),
  GotIt(CardLabels.GOT_IT),
  NotNow(CardLabels.NOT_NOW),
  MoreTime(CardLabels.MORE_TIME),
  Skip(CardLabels.SKIP),
}

/**
 * Everything one reminder card shows. Buttons are in the PC's order, and the first is the main one. A notification
 * can only hold three, so it gets the first three, and the card in the app gets them all.
 */
data class CardPlan(
  val kind: String,
  val title: String,
  val detail: String,
  val buttons: List<CardButton>,
  val offersSaveSpot: Boolean,
  val snoozeMinutes: Int,
) {
  val notificationButtons: List<CardButton> get() = buttons.take(MAX_NOTIFICATION_BUTTONS)

  companion object {
    const val MAX_NOTIFICATION_BUTTONS = 3
  }
}

/** Which card a reminder gets, ported from the PC's ReminderWindow, App.ReminderCards and Activation. */
object CardRules {
  /** Whether an item is worth a Start: anything that doesn't repeat on a schedule, except an event. */
  fun canStart(item: Item): Boolean =
    item.recurrence == null && item.kind in setOf(ItemKind.Task, ItemKind.Deadline, ItemKind.Exam, ItemKind.Reminder)

  /** Only tasks, deadlines and exams offer Start. A plain reminder is something to do or put off. */
  fun cardOffersStart(item: Item): Boolean = canStart(item) && item.kind != ItemKind.Reminder

  /** The kinds whose card Done finishes. An exam's alert comes before the exam, so it's only an alert. */
  fun finishesKind(kind: ItemKind): Boolean = kind == ItemKind.Reminder || kind == ItemKind.Task || kind == ItemKind.Deadline

  /** Whether the card's main button is Done (rather than Got it): one that keeps reminding, or a kind that can be finished. */
  fun cardFinishes(item: Item): Boolean = item.repeatMinutes != null || finishesKind(item.kind)

  /** "Task", "Exam": the small line over the title, in sentence case. */
  fun kindLabel(kind: ItemKind): String = kind.name

  /** Not now waits for the item's own repeat when it keeps reminding, or 15 minutes. */
  fun snoozeMinutes(item: Item): Int = ReminderPlan.notNowMinutes(item)

  /**
   * The card for a reminder. [followUp] is set on the one 10 more minutes (or Not now) brought back. [dueOn] is the
   * date the reminder was for, which a repeating item may have moved on from.
   */
  fun plan(
    item: Item,
    message: String?,
    followUp: Boolean,
    dueOn: LocalDate?,
    today: LocalDate,
    lastSpotSaved: LocalDateTime?,
    now: LocalDateTime,
  ): CardPlan {
    val finishes = cardFinishes(item)
    val transition = TransitionAssist.applies(item)
    val buttons = buildList {
      if (cardOffersStart(item)) add(CardButton.Start)
      if (!transition || finishes) add(if (finishes) CardButton.Done else CardButton.GotIt)
      if (!transition) add(CardButton.NotNow) else if (TransitionAssist.offersMoreTime(item, followUp)) add(CardButton.MoreTime)
      if (transition) add(CardButton.Skip)
    }
    val shown = ReminderCards.of(item.copy(dueDate = dueOn ?: item.dueDate), message, today)
    return CardPlan(
      kind = kindLabel(item.kind),
      title = shown.title,
      detail = shown.detail,
      buttons = buttons,
      offersSaveSpot = transition && TransitionAssist.offersSaveSpot(lastSpotSaved, now),
      snoozeMinutes = snoozeMinutes(item),
    )
  }

  /**
   * A card closed without an answer, such as one swiped away, comes back once after the snooze time. The card that
   * came back doesn't come back again. One that keeps reminding needs nothing extra, since it comes back anyway.
   */
  fun comesBack(item: Item, cameBack: Boolean): Boolean = !cameBack && !item.done && !item.canceled && item.repeatMinutes == null

  /** When a card swiped away now comes back. */
  fun comeBackAt(item: Item, now: LocalDateTime): LocalDateTime = now.plusMinutes(snoozeMinutes(item).toLong())

  /** A card with Start, unanswered long enough, can mean "after this". */
  fun mayHold(item: Item): Boolean = cardOffersStart(item)

  /** What the phone says after 10 more minutes and Skip, the same as Discord's replies. */
  fun moreTimeReply(title: String) = "Back once in ${TransitionAssist.FOLLOW_UP_MINUTES} minutes: $title"

  fun skipReply(title: String) = "Okay. $title is still on your list."
}
