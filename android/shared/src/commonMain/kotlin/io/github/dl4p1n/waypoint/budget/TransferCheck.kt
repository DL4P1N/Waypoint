package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class TransferState { Confirmed, NotSeenYet, Missed }

/**
 * Money seen moving: a checking export row going out, a checking row bank sync on the PC saw going out (with Teller's
 * id), or a brokerage deposit email coming in. Cents is positive.
 */
data class TransferSighting(val date: LocalDate, val cents: Long, val description: String, val fromEmail: Boolean, val bankSyncId: String? = null) {
  val fromBankSync: Boolean get() = bankSyncId != null
}

/** One past scheduled transfer and whether it was seen happening, with what showed it when it was. */
data class TransferStatus(val label: String, val due: LocalDate, val cents: Long, val state: TransferState, val note: String, val investing: Boolean, val seen: TransferSighting? = null)

/**
 * Checks past scheduled savings transfers and investing purchases against what's been seen: checking exports, what
 * bank sync on the PC saw leave checking, and brokerage deposit emails. Ported from the PC's TransferCheck. It names the brokerage from the bank profiles, which
 * call it "brokerage" until the PC has sent its own.
 */
object TransferCheck {
  /** The brokerage's name in the bank profiles in use. */
  val brokerageName: String get() = BankProfiles.current.brokerageName

  /** Days a transfer gets to show up before it counts as missed. */
  const val GRACE_DAYS = 4
  const val LOOK_BACK_DAYS = 35

  /** A transfer can post a little before its date, such as one sent early ahead of a weekend. A bill seen paid gets the same days. */
  internal const val EARLY_DAYS = 3
  private const val LATE_DAYS = 7
  private const val CLOSE_CENTS = 100L

  /** A checking export row and a bank sync row this many days apart, for the same cents, are the same money. */
  const val SAME_MONEY_DAYS = 2

  /** Each scheduled transfer that fell in the last few weeks, oldest first. */
  fun check(today: LocalDate, schedule: List<ScheduledItem>, addedOn: Map<Long, LocalDate>, sightings: List<TransferSighting>, checkingThrough: LocalDate?): List<TransferStatus> {
    val unused = join(sightings).toMutableList()
    val statuses = mutableListOf<TransferStatus>()
    for ((item, day) in past(today, schedule, addedOn)) {
      val cents = -item.amountOn(day)
      val investing = SavingsPlan.isInvesting(item.label)
      val seen = take(unused, item, day)
      if (seen != null) {
        unused.remove(seen)
        val where = when {
          seen.fromEmail -> "an older $brokerageName deposit email"
          seen.fromBankSync -> "bank sync"
          else -> "the checking export"
        }
        statuses += TransferStatus(item.label, day, cents, TransferState.Confirmed, "Seen in $where ${BudgetText.short(seen.date)}", investing, seen)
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
            "No checking export shows it, so I can't tell"
          }
          TransferStatus(item.label, day, cents, TransferState.NotSeenYet, note, investing)
        }
      }
    }
    return statuses
  }

  /** Whether this is a transfer out of checking that's checked against what was seen. */
  fun watches(item: ScheduledItem): Boolean = item.isBill && item.account == null && SavingsPlan.isTransfer(item.label)

  /**
   * The dates of coming transfers that were already seen leaving checking, by schedule id: one sent a few days early,
   * ahead of a weekend say, whose money is out of the checking balance before its date. The forecast leaves those
   * dates out so the money isn't taken off twice. Past transfers take the rows that are theirs first, as [check]
   * gives them, and each row left stands for one date, the nearest. A deposit email doesn't count, since it shows
   * money arriving at the brokerage and takes nothing off checking here. The PC's SeenEarly.
   */
  fun seenEarly(today: LocalDate, schedule: List<ScheduledItem>, addedOn: Map<Long, LocalDate>, sightings: List<TransferSighting>): Map<Long, Set<LocalDate>> {
    val unused = join(sightings).toMutableList()
    for ((item, day) in past(today, schedule, addedOn)) take(unused, item, day)?.let { unused.remove(it) }
    unused.removeAll { it.fromEmail || it.date > today }

    val early = mutableMapOf<Long, Set<LocalDate>>()
    var day = today
    while (unused.isNotEmpty() && day <= today.plusDays(EARLY_DAYS.toLong())) {
      for (item in schedule.filter { watches(it) && BudgetMath.falls(it, day) }) {
        val taken = take(unused, item, day) ?: continue
        unused.remove(taken)
        early[item.id] = (early[item.id] ?: emptySet()) + day
      }
      day = day.plusDays(1)
    }
    return early
  }

  /** Each watched transfer's dates in the last few weeks, before today and since it was added, oldest first. */
  private fun past(today: LocalDate, schedule: List<ScheduledItem>, addedOn: Map<Long, LocalDate>): List<Pair<ScheduledItem, LocalDate>> {
    val due = mutableListOf<Pair<ScheduledItem, LocalDate>>()
    for (item in schedule.filter { watches(it) }) {
      var from = today.minusDays(LOOK_BACK_DAYS.toLong())
      addedOn[item.id]?.let { added -> if (added > from) from = added }
      var day = from
      while (day < today) {
        if (BudgetMath.falls(item, day)) due += item to day
        day = day.plusDays(1)
      }
    }
    return due.sortedBy { it.second }
  }

  /** The unused sighting that fits a transfer's date, the nearest one, or null. */
  private fun take(unused: List<TransferSighting>, item: ScheduledItem, day: LocalDate): TransferSighting? {
    val cents = -item.amountOn(day)
    return unused.filter { fits(it, item.label, day, cents) }.minByOrNull { abs(it.date.toEpochDay() - day.toEpochDay()) }
  }

  /**
   * The sightings with each bank sync row that's the same money as a checking export row dropped: the same cents
   * within [SAME_MONEY_DAYS] days, nearest first, each export row standing in for one bank sync row.
   */
  fun join(sightings: List<TransferSighting>): List<TransferSighting> {
    val exports = sightings.filter { !it.fromEmail && !it.fromBankSync }.toMutableList()
    // By identity, as the PC's reference equality: two sightings can be equal data and still be two rows.
    val dropped = mutableListOf<TransferSighting>()
    for (synced in sightings.filter { it.fromBankSync }) {
      val same = exports
        .filter { it.cents == synced.cents && abs(it.date.toEpochDay() - synced.date.toEpochDay()) <= SAME_MONEY_DAYS }
        .minByOrNull { abs(it.date.toEpochDay() - synced.date.toEpochDay()) }
      if (same != null) {
        exports.remove(same)
        dropped += synced
      }
    }
    return sightings.filter { sighting -> dropped.none { it === sighting } }
  }

  /** A brokerage deposit email and the checking row for the same transfer land within this many days of each other. */
  const val CUSHION_MATCH_DAYS = 4

  /**
   * Money moved to the cushion after the day its balance was set ([after]), from sightings that already read as the
   * brokerage: checking export rows, rows bank sync saw leave checking, and older deposit emails (CushionMoved). A bank
   * sync row that's the same money as an export row is dropped first ([join]). Then each email, whose money was added
   * to the cushion when it came, stands in for one remaining row of the same cents within [CUSHION_MATCH_DAYS] days,
   * nearest first, and that row isn't counted. Rows are taken by date, export rows before bank sync rows on the same
   * day, and each email is taken in the order given.
   */
  fun cushionMoved(after: LocalDate, sightings: List<TransferSighting>): Long = cushionCounted(after, sightings).sumOf { it.cents }

  /** The rows [cushionMoved] adds to the cushion, in the order it takes them (CushionCounted). */
  fun cushionCounted(after: LocalDate, sightings: List<TransferSighting>): List<TransferSighting> {
    val emails = sightings.filter { it.fromEmail }.toMutableList()
    val counted = mutableListOf<TransferSighting>()
    for (row in join(sightings).filter { !it.fromEmail }.sortedWith(compareBy<TransferSighting> { it.date }.thenBy { it.fromBankSync })) {
      val email = emails.filter { it.cents == row.cents && abs(it.date.toEpochDay() - row.date.toEpochDay()) <= CUSHION_MATCH_DAYS }
        .minByOrNull { abs(it.date.toEpochDay() - row.date.toEpochDay()) }
      if (email != null) emails.remove(email)
      else if (row.date > after) counted += row
    }
    return counted
  }

  /**
   * Money moved to savings after the day its balance was set ([after]), less what came back, from sightings that
   * already read as savings: checking export rows and rows bank sync saw, cents positive into savings and negative back
   * out (SavingsMoved). A bank sync row that's the same money as an export row is dropped first ([join]). No deposit
   * email ever told of savings, so none stands in here.
   */
  fun savingsMoved(after: LocalDate, sightings: List<TransferSighting>): Long =
    join(sightings).filter { !it.fromEmail && it.date > after }.sumOf { it.cents }

  /** The statuses for the Until payday page, with where the checking comes from. */
  fun section(statuses: List<TransferStatus>, checkingThrough: LocalDate?, hasDepositEmails: Boolean, bankSyncThrough: LocalDate? = null): ReportSection {
    if (statuses.isEmpty()) return ReportSection("TRANSFERS", emptyList())

    val rows = statuses.sortedByDescending { it.due }
      .map { ReportRow("${it.label}, ${BudgetText.short(it.due)}: ${stateText(it.state)}. ${it.note}.", BudgetText.money(it.cents)) }
      .toMutableList()

    val sources = mutableListOf<String>()
    checkingThrough?.let { sources += "checking exports through ${BudgetText.short(it)}" }
    bankSyncThrough?.let { sources += "bank sync through ${BudgetText.short(it)}" }
    if (hasDepositEmails) sources += "older $brokerageName deposit emails"

    rows += ReportRow(if (sources.isNotEmpty()) {
      val list = if (sources.size == 1) sources[0] else "${sources.dropLast(1).joinToString(", ")} and ${sources.last()}"
      "Checked against $list."
    } else {
      "Nothing to check these against yet. Import a checking CSV or link checking with bank sync."
    }, "")
    if (statuses.any { it.investing }) rows += ReportRow("For investing, this shows the money moving. Purchases inside ${BankProfiles.current.brokerageSaid} aren't read.", "")
    return ReportSection("TRANSFERS", rows)
  }

  fun stateText(state: TransferState): String = when (state) {
    TransferState.Confirmed -> "Confirmed"
    TransferState.Missed -> "Not seen yet"
    TransferState.NotSeenYet -> "Not seen yet"
  }

  /** Close to the amount, near the date, and plainly a transfer. */
  private fun fits(sighting: TransferSighting, label: String, day: LocalDate, cents: Long): Boolean {
    if (!close(sighting.cents, cents) || sighting.date < day.minusDays(EARLY_DAYS.toLong()) || sighting.date > day.plusDays(LATE_DAYS.toLong())) return false
    return sighting.fromEmail ||
      BankProfiles.current.transferWording.containsMatchIn(sighting.description) ||
      SearchWords.words(label).any { it.length >= 4 && sighting.description.contains(it, ignoreCase = true) }
  }

  /** Whether money seen is about an expected amount: within a dollar, or a hundredth of it when that's more. */
  internal fun close(seenCents: Long, cents: Long): Boolean = abs(seenCents - cents) <= maxOf(CLOSE_CENTS, cents / 100)
}

/**
 * What bank sync on the PC saw leave checking, from the synced bank_transfers preference the PC writes (its
 * BankTransfers): the last day it read checking, and each posted row as a sighting, money back from savings with
 * negative cents. Pending is what was still waiting to leave at the last sync, already off the balance the bank gives:
 * it shows a bill or autopay due today as paid ([DueNow]) and nothing else, with the card it pays when it's a payment
 * to one. The phone only reads it.
 */
data class BankTransfers(val through: LocalDate?, val sightings: List<TransferSighting>, val pending: List<PaidRow> = emptyList()) {
  companion object {
    const val PREFERENCE_KEY = "bank_transfers"
    val NONE = BankTransfers(null, emptyList())

    /** The kept value, or none when it's missing or can't be read. */
    fun parse(json: String?): BankTransfers {
      if (json.isNullOrBlank()) return NONE
      return runCatching {
        val root = Json.parseToJsonElement(json).jsonObject
        val through = root["through"]?.jsonPrimitive?.contentOrNull?.let(BudgetText::date)
        val rows = root["rows"]?.jsonArray.orEmpty().mapNotNull { node ->
          val row = node as? JsonObject ?: return@mapNotNull null
          val id = row["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
          val on = row["on"]?.jsonPrimitive?.contentOrNull?.let(BudgetText::date) ?: return@mapNotNull null
          val cents = row["cents"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
          TransferSighting(on, cents, row["description"]?.jsonPrimitive?.contentOrNull ?: "", false, id)
        }
        val pending = root["pending"]?.jsonArray.orEmpty().mapNotNull { node ->
          val row = node as? JsonObject ?: return@mapNotNull null
          val on = row["on"]?.jsonPrimitive?.contentOrNull?.let(BudgetText::date) ?: return@mapNotNull null
          val cents = row["cents"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
          PaidRow(on, cents, row["card"]?.jsonPrimitive?.contentOrNull)
        }
        BankTransfers(through, rows, pending)
      }.getOrDefault(NONE)
    }
  }
}
