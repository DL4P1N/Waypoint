package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.data.extras.canMark
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.todo.RescheduleChoice
import io.github.dl4p1n.waypoint.todo.RowAction
import io.github.dl4p1n.waypoint.todo.RowActions
import io.github.dl4p1n.waypoint.todo.RowFacts
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import java.time.LocalDate
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

/*
 * A row's menu on Android's own Item rows. What the menu offers, its order and its words are the shared RowActions
 * (todo/RowActions.kt in the shared module), which the iPhone runs too; these only say what an Item is and turn
 * java.time dates into the shared ones. Written as extensions so they read as RowActions.forItem(...) and so on.
 */

/** What the menu needs to know of an Item. */
fun RowFacts.Companion.of(item: Item) =
  RowFacts(
    done = item.done,
    hasBody = !item.body.isNullOrBlank(),
    isStep = item.parentItemId != null,
    canMarkDose = Doses.canMark(item),
    canWait = WaitingOn.canWait(item.kind, item.done, item.canceled, item.parentItemId != null),
  )

/** What one row's menu offers ([RowActions.forRow]). */
fun RowActions.forItem(
  item: Item,
  canMove: Boolean = false,
  waiting: Boolean = false,
  feedback: Boolean = false,
  start: Boolean = false,
  paused: Boolean = false,
): List<RowAction> = forRow(RowFacts.of(item), canMove, waiting, feedback, start, paused)

/** What the menu offers when several rows are selected ([RowActions.forSeveralRows]). */
fun RowActions.forSeveral(items: Collection<Item>): List<RowAction> = forSeveralRows(items.map { RowFacts.of(it) })

/** The day each Reschedule choice means. Pick a date has none. */
fun RowActions.dateFor(choice: RescheduleChoice, today: LocalDate): LocalDate? = dateFor(choice, today.toKotlinLocalDate())?.toJavaLocalDate()

/** "Moved 3 to Friday, Nov 14." */
fun RowActions.movedSeveral(count: Int, date: LocalDate) = movedSeveral(count, date.toKotlinLocalDate())
