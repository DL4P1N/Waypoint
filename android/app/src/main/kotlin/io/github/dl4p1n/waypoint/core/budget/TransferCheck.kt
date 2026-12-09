package io.github.dl4p1n.waypoint.core.budget

import java.time.LocalDate
import kotlin.math.abs

enum class TransferState { Confirmed, NotSeenYet, Missed }

/** Money seen moving: a checking export row going out, or a brokerage deposit email coming in. Cents is positive. */
data class TransferSighting(val date: LocalDate, val cents: Long, val description: String, val fromEmail: Boolean)

/** One past scheduled transfer and whether it was seen happening. */
data class TransferStatus(val label: String, val due: LocalDate, val cents: Long, val state: TransferState, val note: String, val investing: Boolean)

/**
 * Checks past scheduled savings transfers and investing purchases against what's been seen: checking exports and
 * brokerage deposit emails. Ported from the PC's TransferCheck. The PC names its brokerage profile; the phone has no
 * bank profiles, so it says [BROKERAGE_NAME] where the PC says the brokerage's name.
 */
object TransferCheck {
  /** Stands in for the PC's brokerage profile name. The PC test for the shared vectors uses the same. */
  const val BROKERAGE_NAME = "brokerage"

  /** Days a transfer gets to show up before it counts as missed. */
  const val GRACE_DAYS = 4
  const val LOOK_BACK_DAYS = 35

  private const val EARLY_DAYS = 3
  private const val LATE_DAYS = 7
  private const val CLOSE_CENTS = 100L

  /** Wording in a checking row that says money moved to savings or investing. */
  private val transferWording = Regex(listOf("TRANSFER", "SAVINGS", "INVEST", "BROKERAGE", BROKERAGE_NAME).joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)

  /** Each scheduled transfer that fell in the last few weeks, oldest first. */
  fun check(today: LocalDate, schedule: List<ScheduledItem>, addedOn: Map<Long, LocalDate>, sightings: List<TransferSighting>, checkingThrough: LocalDate?): List<TransferStatus> {
    val due = mutableListOf<Pair<ScheduledItem, LocalDate>>()
    for (item in schedule.filter { it.isBill && it.account == null && SavingsPlan.isTransfer(it.label) }) {
      var from = today.minusDays(LOOK_BACK_DAYS.toLong())
      addedOn[item.id]?.let { added -> if (added > from) from = added }
      var day = from
      while (day < today) {
        if (BudgetMath.falls(item, day)) due += item to day
        day = day.plusDays(1)
      }
    }

    val unused = sightings.toMutableList()
    val statuses = mutableListOf<TransferStatus>()
    for ((item, day) in due.sortedBy { it.second }) {
      val cents = -item.amountOn(day)
      val investing = SavingsPlan.isInvesting(item.label)
      val seen = unused.filter { fits(it, item.label, day, cents) }.minByOrNull { abs(it.date.toEpochDay() - day.toEpochDay()) }
      if (seen != null) {
        unused.remove(seen)
        val where = if (seen.fromEmail) "a $BROKERAGE_NAME deposit email" else "the checking export"
        statuses += TransferStatus(item.label, day, cents, TransferState.Confirmed, "Seen in $where ${BudgetText.short(seen.date)}", investing)
        continue
      }

      val deadline = day.plusDays(GRACE_DAYS.toLong())
      statuses += when {
        today <= deadline -> TransferStatus(item.label, day, cents, TransferState.NotSeenYet, "Transfers can take a few business days", investing)
        checkingThrough != null && checkingThrough >= deadline ->
          TransferStatus(item.label, day, cents, TransferState.Missed, "Not in the checking export through ${BudgetText.short(checkingThrough)}", investing)
        else -> {
          val note = if (checkingThrough != null) {
            "Checking exports only go through ${BudgetText.short(checkingThrough)}, so I can't tell yet"
          } else {
            "No checking export or $BROKERAGE_NAME deposit email shows it, so I can't tell"
          }
          TransferStatus(item.label, day, cents, TransferState.NotSeenYet, note, investing)
        }
      }
    }
    return statuses
  }

  /** The statuses for the Until payday page, with where the checking comes from. */
  fun section(statuses: List<TransferStatus>, checkingThrough: LocalDate?, hasDepositEmails: Boolean): ReportSection {
    if (statuses.isEmpty()) return ReportSection("TRANSFERS", emptyList())

    val rows = statuses.sortedByDescending { it.due }
      .map { ReportRow("${it.label}, ${BudgetText.short(it.due)}: ${stateText(it.state)}. ${it.note}.", BudgetText.money(it.cents)) }
      .toMutableList()

    val sources = mutableListOf<String>()
    checkingThrough?.let { sources += "checking exports through ${BudgetText.short(it)}" }
    if (hasDepositEmails) sources += "$BROKERAGE_NAME deposit emails"

    rows += ReportRow(if (sources.isNotEmpty()) {
      "Checked against ${sources.joinToString(" and ")}."
    } else {
      "Nothing to check these against yet. Import a checking CSV, or connect email for $BROKERAGE_NAME deposit alerts."
    }, "")
    if (statuses.any { it.investing }) rows += ReportRow("For investing, this shows the money moving. Purchases inside $BROKERAGE_NAME aren't read.", "")
    return ReportSection("TRANSFERS", rows)
  }

  fun stateText(state: TransferState): String = when (state) {
    TransferState.Confirmed -> "Confirmed"
    TransferState.Missed -> "Not seen yet"
    TransferState.NotSeenYet -> "Not seen yet"
  }

  /** Close to the amount, near the date, and plainly a transfer. */
  private fun fits(sighting: TransferSighting, label: String, day: LocalDate, cents: Long): Boolean {
    if (abs(sighting.cents - cents) > maxOf(CLOSE_CENTS, cents / 100) || sighting.date < day.minusDays(EARLY_DAYS.toLong()) || sighting.date > day.plusDays(LATE_DAYS.toLong())) return false
    return sighting.fromEmail ||
      transferWording.containsMatchIn(sighting.description) ||
      SearchWords.words(label).any { it.length >= 4 && sighting.description.contains(it, ignoreCase = true) }
  }
}
