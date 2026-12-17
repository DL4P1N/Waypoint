package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.budget.BudgetMath
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.BudgetReport
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetState
import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.budget.CategoryDetail
import io.github.dl4p1n.waypoint.budget.MerchantName
import io.github.dl4p1n.waypoint.budget.NetWorthTrend
import io.github.dl4p1n.waypoint.budget.PaymentAppAnswers
import io.github.dl4p1n.waypoint.budget.PaymentAppRepayment
import io.github.dl4p1n.waypoint.budget.RepaymentQuestion
import io.github.dl4p1n.waypoint.budget.ReportSection
import io.github.dl4p1n.waypoint.budget.SavingsPlan
import io.github.dl4p1n.waypoint.budget.SpendingOutcomes
import io.github.dl4p1n.waypoint.budget.SpendingRow
import io.github.dl4p1n.waypoint.budget.WaitItem
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Figure
import io.github.dl4p1n.waypoint.composeapp.ui.Figures
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.RowMore
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.core.budget.Headings
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/*
 * The Budget page's sections, the Android app's BudgetSections.kt in the iPhone's parts: report lines and rows in
 * square surface panels framed by rules, a red mark on what's over or needs an answer and a white one on what's worth
 * a look, headings in sentence case, and quiet lines where there's nothing yet.
 */

/** Report sections that belong on a page other than Balances. */
private val notBalances = setOf("THIS WEEK", "THIS MONTH", "UNTIL PAYDAY", "WAIT LIST", "COMING UP", "OTHER INCOME", "TRANSFERS")

/** Until payday's report sections, transfers (and whether each was seen at the bank) among them. */
private val paydaySections = setOf("UNTIL PAYDAY", "COMING UP", "TRANSFERS", "OTHER INCOME")
private const val MAX_ATTENTION = 3

/** Purchases sit under their category's line, a little further in. */
private val PURCHASE_INSET = 34.dp

// ---- Overview ----

internal fun LazyListScope.overview(state: BudgetState, actions: BudgetActions) {
  val page = state.page
  val glance = MoneyGlance.of(state)
  page.safeToSpend?.let { safe ->
    item(key = "figures") {
      val cells = listOfNotNull(Figure(BudgetText.money(safe), "safe to spend today"), glance.leftThisWeek?.let { Figure(MoneyGlance.dollars(it), MoneyGlance.LEFT_THIS_WEEK) })
      Figures(cells, calmItem().padding(top = 14.dp))
    }
    // A bare $0.00 says nothing about why, so the reason goes right under it.
    page.safeToSpendReason?.let { item(key = "reason") { QuietLine(it, calmItem().padding(top = 8.dp)) } }
    item(key = "hero-note") { QuietLine(page.heroNote, calmItem().padding(top = 8.dp)) }
  }
  page.staleBalances?.let { item(key = "stale") { QuietLine(it, calmItem().padding(top = 8.dp)) } }

  // A new budget would otherwise be a blank page, so it offers a few ways in, each one a tap away.
  val hasCaps = page.categories.any { (it.monthlyCents ?: 0) > 0 }
  if (!hasCaps && page.accounts.isEmpty()) item(key = "setup") { SetupPanel(state, actions, calmItem()) }

  // Payment app money waiting for an answer, then the last few weeks' answers, which can be changed.
  if (page.repayments.isNotEmpty()) {
    item(key = "repayments-heading") { Box(calmItem()) { GroupHeading(MoneyGlance.paymentsLine(page.repayments.size).replaceFirstChar(Char::uppercase)) } }
    page.repayments.forEach { question -> item(key = "repayment-${question.repayment.key}") { RepaymentCard(question, actions, calmItem()) } }
  }
  if (page.answeredRepayments.isNotEmpty()) {
    item(key = "answered-heading") { Box(calmItem()) { GroupHeading("Answered lately") } }
    page.answeredRepayments.forEachIndexed { at, money ->
      item(key = "answered-${money.key}") { AnsweredRow(money, actions, last = at == page.answeredRepayments.lastIndex, modifier = calmItem()) }
    }
  }

  val attention = BudgetReport.attention(page.report).map(BudgetReport::shortAttention).take(MAX_ATTENTION)
  if (attention.isNotEmpty()) {
    item(key = "attention") { Box(calmItem()) { GroupHeading("Worth a look") } }
    attention.forEachIndexed { index, line ->
      item(key = "attention-$index") {
        PanelRow(last = index == attention.lastIndex, modifier = calmItem(), mark = WaypointTheme.colors.soon) { Words(line, WaypointTheme.type.bodyMedium, Modifier.weight(1f)) }
      }
    }
  }

  val week = page.thisMonth.filter { (it.weekCapCents ?: 0) > 0 || ((it.weekCents ?: 0) > 0 && it.weekCapCents == 0L) }
  if (week.isNotEmpty()) {
    item(key = "week-heading") { Box(calmItem()) { GroupHeading("Left this week") } }
    week.forEachIndexed { at, detail ->
      item(key = "week-cap-${detail.name}") { CapRow(detail.name, detail.weekCapCents ?: 0, detail.weekCents ?: 0, last = at == week.lastIndex, onMenu = { actions.showCategoryMenu(page.categories, detail.name) }, modifier = calmItem()) }
    }
  }
  val month = page.thisMonth.filter { it.period == BudgetPeriod.Month && ((it.capCents ?: 0) > 0 || (it.monthCents > 0 && it.capCents == 0L)) }
  if (month.isNotEmpty()) {
    item(key = "month-heading") { Box(calmItem()) { GroupHeading("Left this month") } }
    month.forEachIndexed { at, detail ->
      item(key = "month-cap-${detail.name}") { CapRow(detail.name, detail.capCents ?: 0, detail.monthCents, last = at == month.lastIndex, onMenu = { actions.showCategoryMenu(page.categories, detail.name) }, modifier = calmItem()) }
    }
  }

  page.goal?.let { goal ->
    item(key = "goal-heading") { Box(calmItem()) { GroupHeading("Savings goal") } }
    item(key = "goal") {
      PanelRow(last = true, modifier = calmItem()) {
        Column(Modifier.weight(1f)) {
          Row(Modifier.fillMaxWidth()) {
            Words("${BudgetText.money(maxOf(goal.savedCents, 0))} of ${BudgetText.money(goal.goal.targetCents)} saved", WaypointTheme.type.bodyLarge, Modifier.weight(1f))
            goal.goal.by?.let { Words("by ${BudgetText.short(it)}", WaypointTheme.type.bodyLarge, Modifier.padding(start = 12.dp), maxLines = 1) }
          }
          FillBar(goal.fill, WaypointTheme.colors.school)
          Words(SavingsPlan.pace(goal, state.today), WaypointTheme.type.bodyMedium, Modifier.padding(top = 6.dp), color = WaypointTheme.colors.secondaryText)
        }
      }
    }
  }

  page.tip?.let { tip ->
    item(key = "tip-heading") { Box(calmItem()) { GroupHeading("One thing to try") } }
    item(key = "tip") { PanelRow(last = true, modifier = calmItem()) { Words(tip, WaypointTheme.type.bodyMedium, Modifier.weight(1f)) } }
  }
}

/** The way into a new budget: a panel of three links. */
@Composable
private fun SetupPanel(state: BudgetState, actions: BudgetActions, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Column(
    modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 16.dp).fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).padding(horizontal = 14.dp, vertical = 12.dp)
  ) {
    Words("Start with one of these. Any of them is enough to begin.", WaypointTheme.type.bodyLarge, Modifier.padding(bottom = 6.dp))
    CardLink("Set a budget for a category, such as groceries", { actions.open(actions.forms.setCap(null)) })
    CardLink("Add a balance, such as checking", { actions.open(actions.forms.setBalance()) })
    if (state.page.payForm == null) CardLink("Tell me how you're paid", { actions.open(actions.forms.paySchedule()) })
  }
}

/**
 * Payment app money waiting for an answer, with three equal choices, as the PC's card: a panel with a red mark at its
 * start, since it's what the bar's dot is for. Paid me back for what I bought shows the purchases it could be for, to
 * pick one or more in order, then Set the shares... opens a form with a share for each.
 */
@Composable
private fun RepaymentCard(question: RepaymentQuestion, actions: BudgetActions, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val money = question.repayment
  // A new answer (some of it shared out) starts the card afresh.
  var picking by remember(money.key, money.sharedCents) { mutableStateOf(false) }
  val picked = remember(money.key, money.sharedCents) { mutableStateListOf<Long>() }
  Column(
    modifier
      .padding(start = PageMargins.Start, end = PageMargins.End, bottom = 6.dp)
      .fillMaxWidth()
      .drawBehind {
        val line = 1.dp.toPx()
        drawRect(colors.surface)
        drawRect(colors.rule, style = Stroke(line))
        drawRect(colors.urgent, topLeft = Offset(line, line), size = Size(3.dp.toPx(), size.height - line * 2))
      }
      .padding(start = 16.dp, end = 14.dp, top = 11.dp, bottom = 4.dp)
  ) {
    Words(PaymentAppAnswers.ask(money), WaypointTheme.type.bodyLarge)
    // Three equal answers, side by side where they fit, as the PC's wrap panel.
    FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
      CardLink(PaymentAppAnswers.PAID_BACK_CHOICE, { picking = !picking })
      CardLink(PaymentAppAnswers.INCOME_CHOICE, { actions.model.run { countRepaymentAsIncome(money.key) } })
      CardLink(PaymentAppAnswers.MOVED_CHOICE, { actions.model.run { clearRepayment(money.key) } })
    }
    Reveal(picking) {
      Column {
        Words(
          if (question.candidates.isNotEmpty()) PaymentAppAnswers.PICK_PURCHASE else PaymentAppAnswers.NO_PURCHASE_FITS,
          WaypointTheme.type.titleSmall,
          Modifier.padding(top = 6.dp, bottom = 4.dp),
          color = colors.secondaryText,
        )
        question.candidates.forEach { candidate ->
          val isPicked = candidate.itemId in picked
          Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).focusOutline().toggleable(isPicked, role = Role.Checkbox) { if (!picked.remove(candidate.itemId)) picked.add(candidate.itemId) },
            verticalAlignment = Alignment.CenterVertically,
          ) {
            TickBox(isPicked, Modifier.padding(end = 12.dp))
            Words(
              PaymentAppAnswers.candidateLabel(candidate, isPicked),
              WaypointTheme.type.bodyMedium.copy(fontWeight = if (isPicked) FontWeight.SemiBold else FontWeight.Normal),
              Modifier.weight(1f).padding(vertical = 10.dp),
            )
          }
        }
        Reveal(picked.isNotEmpty()) {
          CardLink("Set the shares...", { actions.open(actions.forms.shares(money, picked.mapNotNull { id -> question.candidates.firstOrNull { it.itemId == id } })) })
        }
      }
    }
  }
}

/** A link inside a card, lined up with the card's words: no frame, secondary words, a full 44 dp target. */
@Composable
private fun CardLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
  Box(modifier.heightIn(min = 44.dp).focusOutline().clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.CenterStart) {
    Words(text, WaypointTheme.type.labelLarge, Modifier.padding(vertical = 10.dp), color = WaypointTheme.colors.secondaryText)
  }
}

/**
 * An answered payment from the last few weeks, which Change asks about again. One kept on its purchase from before
 * answers could be changed has no Change: its money is in the purchase's own repaid amount, changed there.
 */
@Composable
private fun AnsweredRow(money: PaymentAppRepayment, actions: BudgetActions, last: Boolean, modifier: Modifier = Modifier) {
  PanelRow(last = last, modifier = modifier, padding = PaddingValues(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)) {
    Words(PaymentAppAnswers.answered(money), WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(vertical = 8.dp))
    if (PaymentAppAnswers.canChange(money)) {
      LinkButton("Change", { actions.model.run { reopenRepayment(money.key) } }, Modifier.padding(start = 8.dp), description = PaymentAppAnswers.changeName(money))
    }
  }
}

/** A category at a glance: how much is left of its week or month cap. A tap opens its menu. */
@Composable
private fun CapRow(name: String, cap: Long, spent: Long, last: Boolean, onMenu: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val over = spent > cap
  val left = if (over) "${BudgetText.money(spent - cap)} over" else "${BudgetText.money(cap - spent)} left"
  PanelRow(last = last, modifier = modifier.semantics(mergeDescendants = true) { contentDescription = "$name, $left" }, mark = if (over) colors.urgent else null, onClick = onMenu, onClickLabel = "More") {
    Column(Modifier.weight(1f)) {
      Row(Modifier.fillMaxWidth()) {
        Words(name, WaypointTheme.type.bodyLarge, Modifier.weight(1f), maxLines = 1)
        Words(left, WaypointTheme.type.bodyLarge.copy(fontWeight = if (over) FontWeight.SemiBold else FontWeight.Normal), Modifier.padding(start = 12.dp), color = if (over) colors.urgent else colors.text, maxLines = 1)
      }
      FillBar(if (cap > 0) (spent.toDouble() / cap).coerceIn(0.0, 1.0) else 1.0, if (over) colors.urgent else colors.school)
    }
  }
}

/** A thin bar of how much of something is used: the rule behind, [color] for the part used. Square ends. */
@Composable
private fun FillBar(fill: Double, color: Color) {
  Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp).background(WaypointTheme.colors.rule)) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(fill.toFloat().coerceIn(0f, 1f)).background(color))
  }
}

// ---- Balances ----

internal fun LazyListScope.balances(state: BudgetState) {
  val page = state.page
  val firstOfThisMonth = LocalDate(state.today.year, state.today.month, 1)
  val isCurrent = state.month >= firstOfThisMonth
  val monthEnd = if (isCurrent) state.today else state.month.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
  if (!isCurrent && page.cardsAtMonthEnd.isNotEmpty()) {
    reportSections(listOf(ReportSection("Cards on ${BudgetText.short(monthEnd)}", page.cardsAtMonthEnd)), prefix = "cards")
  }
  if (!isCurrent) {
    item(key = "past") { QuietLine("Only card balances are kept by month.", calmItem().padding(top = 12.dp)) }
    return
  }

  // Checking, cards, the cushion (with its floor and what's past its top) and savings, then net worth.
  val sections = page.report.filter { it.title !in notBalances && it.rows.isNotEmpty() }
  reportSections(sections, prefix = "balances")
  if (sections.isEmpty()) item(key = "none") { QuietLine("No balances yet. Use + and Set a balance.", calmItem().padding(top = 16.dp)) }

  val line = NetWorthTrend.line(page.trend)
  if (line.isNotEmpty() && page.accounts.isNotEmpty()) {
    item(key = "trend-heading") { Box(calmItem()) { GroupHeading("Net worth, last 90 days") } }
    item(key = "trend") { TrendLine(line, calmItem().padding(start = PageMargins.Start, end = PageMargins.End, bottom = 4.dp)) }
  }
  reportSections(listOf(page.trendMonths), prefix = "trend-months")
  reportSections(listOf(page.creditScores), prefix = "scores")
}

/** The net worth snapshots as a small line, highest at the top. A flat one is a straight rule. */
@Composable
private fun TrendLine(points: List<Long>, modifier: Modifier = Modifier) {
  val stroke = WaypointTheme.colors.text
  Canvas(modifier.fillMaxWidth().height(36.dp).semantics { contentDescription = "Net worth over the last 90 days" }) {
    val high = points.max()
    val low = points.min()
    val width = 1.5.dp.toPx()
    if (high == low) {
      drawLine(stroke, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = width)
      return@Canvas
    }
    val path = Path()
    points.forEachIndexed { index, cents ->
      val x = if (points.size == 1) 0f else size.width * index / (points.size - 1)
      val y = size.height * (high - cents).toFloat() / (high - low).toFloat()
      if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, stroke, style = Stroke(width = width, join = StrokeJoin.Miter))
  }
}

// ---- Purchases ----

internal fun LazyListScope.purchases(state: BudgetState, model: BudgetModel, actions: BudgetActions) {
  val page = state.page
  val search = state.search.trim()
  item(key = "search") {
    Input(
      state.search,
      model::search,
      Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 14.dp),
      hint = "Search purchases",
      imeAction = ImeAction.Search,
    )
  }
  val spent = page.month.sumOf { it.monthCents }
  val planned = page.month.sumOf { it.capCents ?: 0 }
  item(key = "total") { QuietLine("${BudgetText.money(spent)} spent of ${BudgetText.money(planned)} budgeted", Modifier.padding(top = 10.dp)) }

  // Purchases with no category count against no cap, so the page says how many there are and how to file them.
  val unfiled = page.month.filter { it.name == BudgetMath.UNCATEGORIZED_LABEL }.sumOf { it.rows.size }
  if (unfiled > 0 && search.isEmpty()) {
    item(key = "unfiled") {
      Words(
        if (unfiled == 1) "1 purchase needs a category. Use its ⋯ button under Uncategorized and choose Change category."
        else "$unfiled purchases need a category. Use the ⋯ button on one under Uncategorized and choose Change category.",
        WaypointTheme.type.bodyMedium,
        calmItem().padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp),
      )
    }
  }

  val shown = state.shownPurchases
  shown.forEach { (detail, rows) ->
    val open = state.isOpen(detail.name)
    val sorted = rows.sortedByDescending { it.date }
    item(key = "gap-${detail.name}") { Spacer(Modifier.height(12.dp)) }
    item(key = "category-${detail.name}") {
      CategoryHeader(detail, open, last = !open, onToggle = { model.toggle(detail.name) }, onMenu = { actions.showCategoryMenu(page.categories, detail.name) }, modifier = calmItem())
    }
    if (open) {
      sorted.forEachIndexed { at, row ->
        item(key = "purchase-${row.id}") { PurchaseRow(row, last = at == sorted.lastIndex, onMenu = { actions.showPurchaseMenu(row, page.categories) }, modifier = calmItem()) }
      }
    }
  }
  if (shown.isEmpty()) {
    item(key = "none") { QuietLine(if (search.isNotEmpty()) "No purchases match \"$search\" this month." else "No purchases this month.", calmItem().padding(top = 16.dp)) }
  }
}

/** A category's line: a tap opens its purchases, ⋯ its menu. SemiBold and marked red when it's over. */
@Composable
private fun CategoryHeader(detail: CategoryDetail, open: Boolean, last: Boolean, onToggle: () -> Unit, onMenu: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val summary = detail.capCents?.let { "${BudgetText.money(detail.monthCents)} of ${BudgetText.money(it)}" } ?: BudgetText.money(detail.monthCents)
  val weight = if (detail.isOver) FontWeight.SemiBold else FontWeight.Normal
  PanelRow(
    last = last,
    modifier = modifier,
    mark = if (detail.isOver) colors.urgent else null,
    onClick = onToggle,
    onClickLabel = if (open) "Close" else "Open",
    padding = PaddingValues(start = 14.dp, end = 0.dp),
  ) {
    Box(Modifier.width(22.dp)) { Chevron(if (open) 90f else 0f, colors.secondaryText) }
    Words(detail.name, WaypointTheme.type.bodyLarge.copy(fontWeight = weight), Modifier.weight(1f).semantics { contentDescription = "${detail.name}, $summary" }, maxLines = 1)
    Words(summary, WaypointTheme.type.bodyMedium.copy(fontWeight = weight), Modifier.padding(start = 12.dp), color = if (detail.isOver) colors.urgent else colors.secondaryText, align = TextAlign.End, maxLines = 1)
    RowMore("More for ${detail.name}", onMenu)
  }
}

/** One purchase, under its category: the merchant and amount, then its day and where it came from, and ⋯ for its menu. */
@Composable
private fun PurchaseRow(row: SpendingRow, last: Boolean, onMenu: () -> Unit, modifier: Modifier = Modifier) {
  val title = if (row.oneOff) "${MerchantName.clean(row.title)} (one-off)" else MerchantName.clean(row.title)
  val amount = if (row.reimbursedCents > 0) "${BudgetText.money(row.netCents)} after repayment" else BudgetText.money(row.amountCents)
  PanelRow(last = last, modifier = modifier, onClick = onMenu, onClickLabel = "More", padding = PaddingValues(start = PURCHASE_INSET, end = 0.dp, top = 6.dp, bottom = 6.dp)) {
    TitleAndDetail(title, "${BudgetText.short(row.date)}  ·  ${row.source}", maxLines = 1)
    Words(amount, WaypointTheme.type.bodyLarge, Modifier.padding(start = 12.dp), maxLines = 1)
    RowMore("More for this purchase", onMenu)
  }
}

// ---- Until payday ----

internal fun LazyListScope.payday(state: BudgetState, actions: BudgetActions) {
  val page = state.page
  val headline = BudgetForms.headline(page.payLine)
  val how = BudgetForms.details(page.payLine)
  item(key = "pay-line") { Words(headline, WaypointTheme.type.bodyLarge, calmItem().fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 14.dp)) }
  if (page.payForm != null) item(key = "got-paid") { LinkButton("I got paid", { actions.open(actions.forms.gotPaid()) }, calmItem().padding(start = PageMargins.Start - 12.dp, top = 4.dp)) }
  if (how.isNotEmpty()) item(key = "how") { HowItsWorkedOut(how) }
  // Until payday, what's coming up, the transfers (each confirmed when the bank shows it, or not seen yet) and other income.
  reportSections(page.report.filter { it.title in paydaySections }, underTitle = BudgetSection.Payday.title, prefix = "payday")
}

@Composable
private fun HowItsWorkedOut(text: String) {
  var open by remember { mutableStateOf(false) }
  Column {
    Row(
      Modifier.padding(start = PageMargins.Start, end = PageMargins.End).heightIn(min = 44.dp).focusOutline().clickable(role = Role.Button, onClickLabel = if (open) "Close" else "Open") { open = !open },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Chevron(if (open) 90f else 0f, WaypointTheme.colors.secondaryText)
      Words("How this is worked out", WaypointTheme.type.labelLarge, Modifier.padding(start = 8.dp))
    }
    Reveal(open) { QuietLine(text, Modifier.padding(bottom = 6.dp)) }
  }
}

// ---- Spending review ----

internal fun LazyListScope.review(state: BudgetState, model: BudgetModel) {
  val page = state.page
  val sections =
    listOf(page.review, BudgetReport.topMerchants(page.month), SpendingOutcomes.forPage(page.outcomes ?: ReportSection("", emptyList()))).filter { it.rows.isNotEmpty() }
  reportSections(sections, underTitle = BudgetSection.Review.title, prefix = "review")
  if (sections.isEmpty()) item(key = "none") { QuietLine("Nothing to review yet.", calmItem().padding(top = 16.dp)) }
  item(key = "patterns") { LinkButton("Look for patterns", model::lookForPatterns, Modifier.padding(start = PageMargins.Start - 12.dp, top = 12.dp)) }
  state.patterns?.let { lines -> item(key = "pattern-lines") { QuietLine(if (lines.isEmpty()) "Nothing stands out yet." else lines.joinToString("\n"), calmItem()) } }
}

// ---- Monthly summary ----

internal fun LazyListScope.summary(state: BudgetState) {
  reportSections(state.page.summary, prefix = "summary")
}

// ---- Waiting purchases ----

internal fun LazyListScope.waiting(state: BudgetState, actions: BudgetActions) {
  val page = state.page
  item(key = "wait-top") { Spacer(Modifier.height(14.dp)) }
  page.waitList.forEachIndexed { at, item ->
    item(key = "wait-${item.id}") { WaitRowView(item, state.now, last = at == page.waitList.lastIndex, onMenu = { actions.showWaitMenu(item) }, modifier = calmItem()) }
  }
  if (page.waitList.isEmpty()) item(key = "none") { QuietLine("Nothing is waiting. Use + to park a purchase for a day or two.") }
  item(key = "hours") { LinkButton("New waits last ${page.defaultWaitHours} hours. Change...", { actions.open(actions.forms.waitHours()) }, Modifier.padding(start = PageMargins.Start - 12.dp, top = 8.dp)) }
}

@Composable
private fun WaitRowView(item: WaitItem, now: LocalDateTime, last: Boolean, onMenu: () -> Unit, modifier: Modifier = Modifier) {
  val ready = item.readyAt <= now
  val whenText = if (ready) "Ready to decide. Use its ⋯ button to choose Bought it or Let it go." else "Ready ${BudgetText.dayAndDate(item.readyAt.date)}, ${BudgetText.shortWithTime(item.readyAt).substringAfter(", ")}"
  val details = item.reason?.takeIf { it.isNotEmpty() }?.let { "$whenText  ·  $it" } ?: whenText
  PanelRow(last = last, modifier = modifier, mark = if (ready) WaypointTheme.colors.soon else null, onClick = onMenu, onClickLabel = "More", padding = PaddingValues(start = 14.dp, end = 0.dp, top = 10.dp, bottom = 10.dp)) {
    TitleAndDetail(item.description, details, titleStyle = WaypointTheme.type.bodyLarge.copy(fontWeight = if (ready) FontWeight.SemiBold else FontWeight.Normal))
    Words(BudgetText.money(item.priceCents), WaypointTheme.type.bodyLarge, Modifier.padding(start = 12.dp), maxLines = 1)
    RowMore("More for ${item.description}", onMenu)
  }
}

// ---- Shared rows ----

/** A quiet line in secondary words, in from the page's sides. */
@Composable
private fun QuietLine(text: String, modifier: Modifier = Modifier) {
  Words(text, WaypointTheme.type.bodyMedium, modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End), color = WaypointTheme.colors.secondaryText)
}

/**
 * Report sections, each under its heading in sentence case (left out when it only repeats the page's title) as one
 * panel: a line's label and its figure at the end, SemiBold with a red mark when it's flagged.
 */
private fun LazyListScope.reportSections(sections: List<ReportSection>, underTitle: String? = null, prefix: String) {
  sections.filter { it.rows.isNotEmpty() }.forEachIndexed { index, section ->
    val heading = Headings.sentence(section.title)
    if (heading.isNotEmpty() && !heading.equals(underTitle, ignoreCase = true)) item(key = "$prefix-heading-$index") { Box(calmItem()) { GroupHeading(heading) } }
    else item(key = "$prefix-gap-$index") { Spacer(Modifier.height(14.dp)) }
    section.rows.forEachIndexed { row, line ->
      item(key = "$prefix-$index-$row") { ReportLine(line.label, line.value, line.flagged, last = row == section.rows.lastIndex, modifier = calmItem()) }
    }
  }
}

@Composable
private fun ReportLine(label: String, value: String, flagged: Boolean, last: Boolean, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val weight = if (flagged) FontWeight.SemiBold else FontWeight.Normal
  PanelRow(last = last, modifier = modifier.semantics(mergeDescendants = true) {}, mark = if (flagged) colors.urgent else null) {
    Words(label, WaypointTheme.type.bodyMedium.copy(fontWeight = weight), Modifier.weight(1f))
    if (value.isNotEmpty()) Words(value, WaypointTheme.type.bodyMedium.copy(fontWeight = weight), Modifier.padding(start = 12.dp), align = TextAlign.End)
  }
}
