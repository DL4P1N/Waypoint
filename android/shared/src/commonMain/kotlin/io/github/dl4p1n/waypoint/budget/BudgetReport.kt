package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** The Budget page's sections, ported from the PC's BudgetReport with the same titles and wording. */
object BudgetReport {
  /** How close a statement close has to be for paying before it to be the thing to do. */
  const val CLOSE_SOON_DAYS = 3

  /** A balance is stale once it was last set more than this many days ago. */
  const val STALE_DAYS = 7

  private val thirty = Decimal.parse("0.30")
  private val ten = Decimal.parse("0.10")

  fun build(
    today: LocalDate,
    categories: List<BudgetCategory>,
    monthSpending: List<SpendingRow>,
    accounts: List<BudgetAccount>,
    schedule: List<ScheduledItem>,
    received: List<PayDeposit>? = null,
    numbers: MoneyNumbers = MoneyNumbers.USUAL,
  ): List<ReportSection> {
    val sections = mutableListOf<ReportSection>()
    val counted = monthSpending.filter { !it.oneOff }
    val weekStart = BudgetMath.weekStart(today)
    val monthStart = today.withDayOfMonth(1)

    sections += ReportSection("THIS WEEK", categories.filter { it.period == BudgetPeriod.Week }.map { category ->
      val spent = counted.filter { it.category == category.name && it.date >= weekStart }.sumOf { it.netCents }
      capRow(category, spent, category.monthlyCents?.let(BudgetMath::weeklyCap))
    })

    sections += ReportSection("THIS MONTH", categories.filter { it.period == BudgetPeriod.Month }.map { category ->
      capRow(category, counted.filter { it.category == category.name && it.date >= monthStart }.sumOf { it.netCents }, category.monthlyCents)
    })

    val cards = accounts.filter { it.kind == AccountKind.Card }
    if (cards.isNotEmpty()) sections += ReportSection("CARDS", cards.flatMap { cardRows(it, today) } + allCards(cards))

    accounts.firstOrNull { it.kind == AccountKind.Checking }?.let { checking ->
      val forecast = BudgetMath.forecast(checking.balanceCents, today, BudgetMath.FORECAST_DAYS, schedule, cards, received)
      val ahead = BudgetMath.lowestAhead(checking.balanceCents, today, BudgetMath.FORECAST_DAYS, schedule, cards, received)
      val minimum = BudgetText.money(numbers.checkingMinimumCents)

      // What fell due and no bank has shown paid is still to come out, so the page says where that leaves checking.
      val due = BudgetMath.flows(today, 0, schedule, cards, received)
      val afterDue = checking.balanceCents + due.sumOf { it.cents }
      val dueWhen = if (due.all { it.dueOn == today }) "what's due today" else "what's due by today"
      sections += ReportSection("CHECKING", listOfNotNull(
        ReportRow("${checking.name} (as of ${short(checking.updatedOn)})", money(checking.balanceCents), checking.balanceCents < numbers.checkingMinimumCents,
          "${checking.name} is at ${money(checking.balanceCents)}, under your $minimum checking minimum."),
        if (due.isNotEmpty()) {
          ReportRow("After $dueWhen", money(afterDue), checking.balanceCents >= numbers.checkingMinimumCents && afterDue < numbers.checkingMinimumCents,
            "Checking drops to ${money(afterDue)} after $dueWhen, under your $minimum checking minimum.")
        } else {
          null
        },
        if (ahead != null) {
          ReportRow("Lowest ahead, ${short(ahead.second)}", money(ahead.first), ahead.first < numbers.checkingMinimumCents,
            "Checking dips to ${money(ahead.first)} on ${short(ahead.second)}, under your $minimum checking minimum.")
        } else {
          ReportRow("Lowest ahead", "Nothing scheduled")
        },
        ReportRow("Projected ${short(forecast.endOn)}", money(forecast.endCents)),
      ))

      // A one-off deposit is no payday, so with no income that repeats there's nothing to count the days until.
      if (schedule.any { it.amountCents > 0 && it.pattern != PayPattern.Once }) {
        sections += untilPayday(BudgetMath.untilPayday(checking.balanceCents, today, schedule, cards, received), received, today)
      }
    }

    accounts.firstOrNull { it.kind == AccountKind.Cushion }?.let { cushion ->
      val target = numbers.cushionTargetCents
      val top = numbers.cushionTopCents
      val short = target - cushion.balanceCents
      val over = cushion.balanceCents - top
      val rows = mutableListOf(
        ReportRow("${cushion.name} (as of ${short(cushion.updatedOn)})", money(cushion.balanceCents), target > 0 && short > 0,
          "Cushion is ${money(short)} short of ${money(target)}."),
      )
      // A target of $0 is no target, so there's nothing to reach and nothing past it.
      if (target > 0) {
        rows += ReportRow("${money(target)} cushion goal", if (short > 0) "${money(short)} to go" else "Met")
        if (over > 0) {
          rows += ReportRow("Past ${money(top)}, ready to invest", money(over), true,
            "Cushion has ${money(over)} more than ${money(top)}, ready to invest when you're ready.")
        }
      }
      sections += ReportSection("CUSHION", rows)
    }

    val assets = accounts.filter { it.kind != AccountKind.Card }.sumOf { it.balanceCents }
    val owed = cards.sumOf { it.balanceCents }
    // With no accounts yet, net worth is only a row of zeros, so it waits until there's a balance.
    if (accounts.isEmpty()) return sections

    sections += ReportSection("NET WORTH", listOf(
      ReportRow("Assets", money(assets)),
      ReportRow("Owed", money(owed)),
      ReportRow("Net worth", money(assets - owed)),
    ))
    return sections
  }

  /**
   * Estimates are labeled as expected, and only a real deposit reads as confirmed. A bill that fell due and is counted
   * as still to come out says so in place of its date.
   */
  private fun untilPayday(outlook: PaydayOutlook, received: List<PayDeposit>?, today: LocalDate): ReportSection {
    val rows = mutableListOf<ReportRow>()
    outlook.payday?.let { payday ->
      rows += ReportRow("${payday.label}, expected ${short(payday.date)}", money(payday.cents))
      rows += ReportRow("Lowest before then, ${short(outlook.lowestOn)}", money(outlook.lowestCents))
    }
    rows += outlook.bills.map { ReportRow("${it.label}, ${it.dueOn?.let { day -> due(day, today) } ?: short(it.date)}", money(it.cents)) }

    // MaxBy keeps the first of equals.
    received?.let { deposits ->
      var last: PayDeposit? = null
      for (deposit in deposits) if (last == null || deposit.receivedOn > last.receivedOn) last = deposit
      last?.let { rows += ReportRow("Last ${it.label.lowercase()}, ${if (it.typed) "typed" else "confirmed"} ${short(it.receivedOn)}", money(it.cents)) }
    }
    return ReportSection("UNTIL PAYDAY", rows)
  }

  /** How a bill counted as still to come out reads in place of its date: "due today", or "due Dec 27". */
  private fun due(day: LocalDate, today: LocalDate): String = if (day == today) "due today" else "due ${short(day)}"

  /**
   * One row per category for a month, in budget order. Anything filed under a category that's since been removed
   * still shows, so no spending goes missing.
   */
  fun categories(month: LocalDate, today: LocalDate, categories: List<BudgetCategory>, spending: List<SpendingRow>): List<CategoryDetail> {
    val last = month.plusMonths(1).minusDays(1)
    val isCurrent = today >= month && today <= last
    val weekStart = BudgetMath.weekStart(today)
    val names = BudgetText.distinctIgnoringCase(categories.map { it.name } + spending.map { it.category })

    return names.map { name ->
      val category = categories.firstOrNull { it.name.equals(name, ignoreCase = true) }
      val cap = category?.monthlyCents
      val period = category?.period ?: BudgetPeriod.Month
      val rows = spending.filter { it.category.equals(name, ignoreCase = true) }
      val monthRows = rows.filter { it.date >= month && it.date <= last }
      val week = rows.filter { !it.oneOff && it.date >= weekStart && it.date <= today }.sumOf { it.netCents }

      CategoryDetail(
        name,
        cap,
        monthRows.filter { !it.oneOff }.sumOf { it.netCents },
        if (isCurrent && period == BudgetPeriod.Week && cap != null) BudgetMath.weeklyCap(cap) else null,
        if (isCurrent) week else null,
        monthRows,
        period,
      )
    }
  }

  /** What's left this week across the weekly categories. One with no weekly cap adds nothing, even when a refund puts its week below zero. */
  fun leftThisWeek(details: List<CategoryDetail>): Long = details.sumOf { detail -> detail.weekCapCents?.let { maxOf(it - (detail.weekCents ?: 0), 0) } ?: 0 }

  /** What's left this month across the monthly categories with a cap, which weekly ones never add to. */
  fun leftThisMonth(details: List<CategoryDetail>): Long =
    details.filter { it.period == BudgetPeriod.Month }.sumOf { detail -> detail.capCents?.let { maxOf(it - detail.monthCents, 0) } ?: 0 }

  /** The Overview's line under safe to spend: "$x left this week  ·  $y left this month". */
  fun heroNote(thisMonth: List<CategoryDetail>): String =
    "${money(leftThisWeek(thisMonth))} left this week  ·  ${money(leftThisMonth(thisMonth))} left this month"

  /** Where the money went this month, biggest first. */
  fun topMerchants(details: List<CategoryDetail>): ReportSection {
    val shown = 6
    val rows = BudgetText.groupIgnoringCase(details.flatMap { it.rows }.filter { !it.oneOff }) { MerchantName.clean(it.title) }
      .map { (name, group) -> Triple(name, group.sumOf { it.netCents }, group.size) }
      .filter { it.second > 0 }
      .sortedByDescending { it.second }
      .take(shown)
      .map { (name, cents, count) -> ReportRow(if (count > 1) "$name ($count)" else name, money(cents)) }
    return ReportSection("TOP MERCHANTS", rows)
  }

  /**
   * The wait list, what's coming up, and any set-aside for other income. A transfer coming up says whether the last
   * one was seen happening. A bill that fell due and is counted as still to come out says it's due, and one due today
   * that a bank has shown paid gives way to its next date.
   */
  fun extras(
    now: LocalDateTime,
    waiting: List<WaitItem>,
    schedule: List<ScheduledItem>,
    income: List<OtherIncome>,
    received: List<PayDeposit>? = null,
    transfers: List<TransferStatus>? = null,
  ): List<ReportSection> {
    val sections = mutableListOf<ReportSection>()
    val today = now.date

    if (waiting.isNotEmpty()) {
      sections += ReportSection("WAIT LIST", waiting.map { item ->
        if (item.readyAt <= now) {
          ReportRow("${item.description} is ready to decide on", money(item.priceCents), true,
            "${item.description} (${money(item.priceCents)}): your wait is over. Bought it, or let it go? Waiting purchases has both.")
        } else {
          ReportRow(item.description, "${money(item.priceCents)}, ready ${BudgetText.shortWithTime(item.readyAt)}")
        }
      })
    }

    if (schedule.isNotEmpty()) {
      sections += ReportSection("COMING UP", schedule
        .mapNotNull { item ->
          val owed = item.owed?.minOrNull()
          (owed ?: BudgetMath.nextOccurrence(item, if (item.isBill) today.plusDays(1) else today, received))?.let { Triple(item, it, owed != null) }
        }
        .sortedBy { it.second }
        .map { (item, date, owed) ->
          val whenText = if (owed) due(date, today) else short(date)
          val label = when {
            item.amountCents > 0 -> "${item.label}, expected $whenText"
            item.account != null -> "${item.label} on ${item.account}, $whenText"
            else -> "${item.label}, $whenText"
          }
          ReportRow(label + lastTransfer(item, transfers), money(item.amountOn(date)))
        })
    }

    if (income.isNotEmpty()) {
      val total = income.sumOf { it.amountCents }
      sections += ReportSection("OTHER INCOME", listOf(
        ReportRow("This year, from ${income.size} payments", money(total)),
        ReportRow("Suggested tax set-aside, about 25%", money(BudgetText.multiply(BudgetText.dec(total), BudgetMath.FREELANCE_TAX_SHARE).setScale(0, RoundingMode.DOWN).toLong())),
      ))
    }
    return sections
  }

  private fun lastTransfer(item: ScheduledItem, transfers: List<TransferStatus>?): String =
    transfers?.lastOrNull { it.label == item.label }?.let { " (last one, ${short(it.due)}: ${TransferCheck.stateText(it.state).lowercase()})" } ?: ""

  /** An attention line without the as-of date, to read quickly. */
  fun shortAttention(line: String): String {
    val start = maxOf(line.indexOf(" (as of "), line.indexOf(" (confirmed "))
    val end = line.indexOf(')', maxOf(start, 0))
    return if (start >= 0 && end > start) line.substring(0, start) + line.substring(end + 1) else line
  }

  /**
   * Checking and card balances last set more than a week ago, in one plain line such as "Checking last set 12 days
   * ago, Maple Card 9 days ago", oldest first. Null when they're all recent.
   */
  fun staleLine(accounts: List<BudgetAccount>, today: LocalDate): String? {
    val stale = accounts
      .filter { it.kind == AccountKind.Checking || it.kind == AccountKind.Card }
      .map { (if (it.kind == AccountKind.Checking) "Checking" else it.name) to (today.toEpochDay() - it.updatedOn.toEpochDay()) }
      .filter { it.second > STALE_DAYS }
      .sortedByDescending { it.second }
      .mapIndexed { index, (name, days) -> if (index == 0) "$name last set $days days ago" else "$name $days days ago" }
    return if (stale.isNotEmpty()) stale.joinToString(", ") else null
  }

  /** Only what needs attention, for the Overview. */
  fun attention(sections: List<ReportSection>): List<String> =
    sections.flatMap { it.rows }.filter { it.flagged }.map { it.note ?: "${it.label}: ${it.value}" }

  private fun capRow(category: BudgetCategory, spent: Long, cap: Long?): ReportRow {
    if (cap == null) return ReportRow(category.name, money(spent))
    val left = cap - spent
    val status = if (left >= 0) "${money(left)} left" else "${money(-left)} over"
    return ReportRow(category.name, "${money(spent)} of ${money(cap)}, $status", left < 0,
      "${category.name} is ${money(-left)} over ${if (category.period == BudgetPeriod.Week) "this week's" else "this month's"} ${money(cap)} budget.")
  }

  /** Utilization across every card with a limit. Only with two or more. */
  private fun allCards(cards: List<BudgetAccount>): List<ReportRow> {
    val limited = cards.filter { (it.limitCents ?: 0) > 0 }
    if (limited.size < 2) return emptyList()
    val owed = limited.sumOf { it.balanceCents }
    val limit = limited.sumOf { it.limitCents!! }
    return listOf(ReportRow("All cards", "${money(owed)} of ${money(limit)}, ${BudgetText.percent(BudgetText.divide(BudgetText.dec(owed), BudgetText.dec(limit)))}"))
  }

  private fun cardRows(card: BudgetAccount, today: LocalDate): List<ReportRow> {
    val rows = mutableListOf<ReportRow>()
    val limit = card.limitCents ?: 0
    val used = if (limit > 0) BudgetText.divide(BudgetText.dec(card.balanceCents), BudgetText.dec(limit)) else Decimal.ZERO
    val label = "${card.name} (confirmed ${short(card.updatedOn)})"
    val pay30 = if (limit > 0) BudgetMath.payDownTo(card.balanceCents, limit, thirty) else 0
    val closesIn = card.closeDay?.let { BudgetMath.nextMonthDay(today, it).toEpochDay() - today.toEpochDay() }
    val overThirty = used >= thirty
    val percent = BudgetText.multiply(used, Decimal.of(100)).setScale(0, RoundingMode.HALF_EVEN).toInt()

    // The balance on the statement is what's reported, so with the close a few days off, paying before it is what helps.
    val note = if (overThirty && pay30 > 0) {
      if (closesIn != null && closesIn <= CLOSE_SOON_DAYS) {
        if (closesIn == 0L) {
          "${card.name} closes today. Pay ${money(pay30)} today to get to 30%."
        } else {
          "${card.name} closes ${if (closesIn == 1L) "tomorrow" else BudgetText.dayName(today.plusDays(closesIn).dayOfWeek)}. Pay ${money(pay30)} before then to get to 30%."
        }
      } else {
        "${card.name} is at $percent%. Paying ${money(pay30)} brings it down to 30%."
      }
    } else if (card.alertCents != null && card.balanceCents > card.alertCents) {
      "${card.name} is at ${money(card.balanceCents)}, above the ${money(card.alertCents)} you set to hear about."
    } else {
      // Exactly at 30% there's nothing to pay to get there, and with no alert set there's none to name.
      if (limit > 0) "${card.name} is at $percent%." else null
    }
    // With no limit set there's no share of it to show, only what's owed.
    val value = if (limit > 0) "${money(card.balanceCents)} of ${money(limit)}, ${BudgetText.percent(used)}" else "${money(card.balanceCents)} owed"
    rows += ReportRow(label, value, overThirty || (card.alertCents != null && card.balanceCents > card.alertCents), note)

    card.closeDay?.let { closeDay ->
      val close = BudgetMath.nextMonthDay(today, closeDay)
      val days = close.toEpochDay() - today.toEpochDay()
      rows += ReportRow(when (days) {
        0L -> "  Closes today"
        1L -> "  Closes tomorrow"
        else -> "  Closes ${short(close)}, in $days days"
      }, "")

      // A card already under a share has nothing to pay for it, so that line is left out.
      for ((share, whole) in listOf(thirty to 30, ten to 10)) {
        if (limit > 0) {
          val pay = BudgetMath.payDownTo(card.balanceCents, limit, share)
          if (pay > 0) rows += ReportRow("  Pay ${money(pay)} to get down to $whole%", "")
        }
      }
    }
    return rows
  }

  private fun short(date: LocalDate): String = BudgetText.short(date)

  private fun money(cents: Long): String = BudgetText.money(cents)
}
