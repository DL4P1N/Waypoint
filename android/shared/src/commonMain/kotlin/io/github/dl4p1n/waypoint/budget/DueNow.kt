package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.math.abs
import kotlinx.datetime.LocalDate

/**
 * Money a bank showed moving: a row going out of checking, a payment to a card, or a charge on a card. Cents is
 * positive, and Card is the card for the last two.
 */
data class PaidRow(val date: LocalDate, val cents: Long, val card: String? = null)

/**
 * What the banks have shown lately. Exported are rows going out in checking's exports and Synced what bank sync on the
 * PC saw leave checking, pending ones and debit card purchases included, both without payments to a card. CardPayments
 * are payments to each card from any source, and CardCharges the purchases on each card.
 */
data class PaidRows(val exported: List<PaidRow>, val synced: List<PaidRow>, val cardPayments: List<PaidRow>, val cardCharges: List<PaidRow>) {
  companion object {
    val NONE = PaidRows(emptyList(), emptyList(), emptyList(), emptyList())
  }
}

/**
 * Finds the bills and card autopays that fell due today, or since a balance was set, and that no bank has shown paid,
 * ported from the PC's DueNow. The forecast starts tomorrow, so without this money due today would be counted nowhere:
 * not in a balance from before it left, and not in what's still to come.
 */
object DueNow {
  /** How many days back a bill or autopay still counts, the same days a balance stays fresh for "can I afford this?". */
  const val BACK_DAYS = AffordCheck.STALE_DAYS

  /** How far back bank rows are read, which is as far back as an overdue to-do can be seen paid. */
  const val ROW_DAYS = TransferCheck.LOOK_BACK_DAYS

  /**
   * How many more days back a bill that isn't counted still takes the row that paid it: a row that could show a counted
   * bill paid is at most a few days older than the oldest of them, and belongs to a bill a few days either side.
   */
  private const val CLAIM_DAYS = 2 * TransferCheck.EARLY_DAYS

  /**
   * The schedule with each bill's [ScheduledItem.owed] dates. A bill counts on today's date, even when its balance was
   * set today, and on a date after the day its balance was set, up to [BACK_DAYS] back. One on the day a balance was
   * set earlier is taken to be in that balance. The balance is checking's, or the card's for a bill charged to a card
   * with an autopay day. A date already in owed, as an open to-do's is, always counts. Income never does: money that
   * was due and hasn't arrived isn't added.
   * A bill is left out when a row shows it paid: about its amount, from a few days before its date to today, out of
   * checking, or on its card for one charged to a card. Each row shows one bill paid, earlier dates first. A bill from
   * the days before that isn't counted takes the row that paid it too, when one is within a few days of its date, so
   * that row can't show a later bill of the same amount paid.
   */
  fun bills(today: LocalDate, items: List<ScheduledItem>, accounts: List<BudgetAccount>, rows: PaidRows): List<ScheduledItem> {
    val checking = accounts.firstOrNull { it.kind == AccountKind.Checking }
    val fromChecking = joined(rows.exported, rows.synced)
    val onCards = ordered(rows.cardCharges).toMutableList()

    // A transfer seen leaving early already has its row, which can't show a bill paid as well.
    for (item in items.filter { !it.sent.isNullOrEmpty() }) {
      for (day in item.sent!!.sorted()) take(fromChecking, null, day, -item.amountOn(day), today)
    }

    class Due(val index: Int, val day: LocalDate, val card: BudgetAccount?, val counts: Boolean)
    val due = mutableListOf<Due>()
    items.forEachIndexed { index, item ->
      if (!item.isBill) return@forEachIndexed
      val card = item.account?.let { name -> accounts.firstOrNull { it.kind == AccountKind.Card && it.autopayDay != null && it.name.equals(name, ignoreCase = true) } }
      val since = (card ?: checking)?.updatedOn
      val days = mutableMapOf<LocalDate, Boolean>()
      val first = today.minusDays(BACK_DAYS.toLong())
      var day = first.minusDays(CLAIM_DAYS.toLong())
      while (day <= today) {
        if (item.sent?.contains(day) != true && BudgetMath.falls(item, day)) days[day] = day >= first && (day == today || (since != null && day > since))
        day = day.plusDays(1)
      }
      for (owed in item.owed.orEmpty()) days[owed] = true
      due += days.entries.sortedBy { it.key }.map { Due(index, it.key, card, it.value) }
    }

    val owed = mutableMapOf<Int, MutableSet<LocalDate>>()
    for (entry in due.sortedWith(compareBy<Due> { it.day }.thenBy { it.index })) {
      // One that isn't counted only takes a row close to its own date, which leaves a later bill's row alone.
      val near = entry.day.plusDays(TransferCheck.EARLY_DAYS.toLong())
      val through = if (entry.counts || near > today) today else near
      val cents = -items[entry.index].amountOn(entry.day)
      val seen = if (entry.card == null) take(fromChecking, null, entry.day, cents, through) else take(onCards, entry.card.name, entry.day, cents, through)
      if (entry.counts && !seen) owed.getOrPut(entry.index) { mutableSetOf() } += entry.day
    }

    return items.mapIndexed { index, item ->
      val days = owed[index]
      if (days != null) item.copy(owed = days) else if (item.owed == null) item else item.copy(owed = null)
    }
  }

  /**
   * The accounts with each card's [BudgetAccount.autopayOwedOn]. An autopay counts when its day is today, or after the
   * days checking's and the card's balances were set, up to [BACK_DAYS] back: a balance set since is taken to show it.
   * It's left out when the card has a payment from the autopay's day to today, whatever the amount, since the card's
   * balance is already down by it. Payments from the few days before leave it out only when they come to half of what the card
   * owes: a small one made by hand doesn't stop the autopay.
   */
  fun autopays(today: LocalDate, accounts: List<BudgetAccount>, rows: PaidRows): List<BudgetAccount> {
    val checking = accounts.firstOrNull { it.kind == AccountKind.Checking } ?: return accounts
    return accounts.map { card ->
      val autopayDay = card.autopayDay
      if (card.kind != AccountKind.Card || autopayDay == null) return@map card

      var day = today
      while (day >= today.minusDays(BACK_DAYS.toLong())) {
        if (BudgetMath.onDay(day.year, day.monthValue, autopayDay) == day) {
          val counts = (day == today || (day > checking.updatedOn && day > card.updatedOn)) &&
            !autopaySeen(card, day, today, rows.cardPayments)
          return@map if (counts) card.copy(autopayOwedOn = day) else card
        }
        day = day.minusDays(1)
      }
      card
    }
  }

  private fun autopaySeen(card: BudgetAccount, day: LocalDate, today: LocalDate, payments: List<PaidRow>): Boolean {
    val from = day.minusDays(TransferCheck.EARLY_DAYS.toLong())
    val near = payments.filter { sameCard(it, card.name) && it.date >= from && it.date <= today }
    return near.any { it.date >= day } || (near.isNotEmpty() && near.sumOf { it.cents } * 2 >= card.balanceCents)
  }

  /** Takes the row that shows a bill paid, the nearest its date and no later than a day, out of the rows still unused. False with none. */
  private fun take(unused: MutableList<PaidRow>, card: String?, day: LocalDate, cents: Long, through: LocalDate): Boolean {
    val from = day.minusDays(TransferCheck.EARLY_DAYS.toLong())
    val seen = unused
      .filter { (card == null || sameCard(it, card)) && it.date >= from && it.date <= through && TransferCheck.close(it.cents, cents) }
      .minWithOrNull(compareBy<PaidRow> { abs(it.date.toEpochDay() - day.toEpochDay()) }.thenBy { it.date }.thenBy { it.cents })
    return seen != null && unused.remove(seen)
  }

  /**
   * Checking's rows with each bank sync row that's the same money as an export row dropped, as [TransferCheck.join]
   * drops them: the same cents within a couple of days, each export row standing in for one.
   */
  private fun joined(exported: List<PaidRow>, synced: List<PaidRow>): MutableList<PaidRow> {
    val rows = ordered(exported).toMutableList()
    val spare = rows.toMutableList()
    for (row in ordered(synced)) {
      val same = spare
        .filter { it.cents == row.cents && abs(it.date.toEpochDay() - row.date.toEpochDay()) <= TransferCheck.SAME_MONEY_DAYS }
        .minByOrNull { abs(it.date.toEpochDay() - row.date.toEpochDay()) }
      if (same == null) rows += row else spare.remove(same)
    }
    return rows
  }

  /** Rows by date, then amount, then card, so the same rows are taken whatever order they were read in. */
  private fun ordered(rows: List<PaidRow>): List<PaidRow> = rows.sortedWith(compareBy<PaidRow> { it.date }.thenBy { it.cents }.thenBy { it.card })

  private fun sameCard(row: PaidRow, card: String): Boolean = row.card.equals(card, ignoreCase = true)
}
