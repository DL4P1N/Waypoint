package io.github.dl4p1n.waypoint.ui.budget

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.calmFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.budget.Briefing
import io.github.dl4p1n.waypoint.budget.BudgetMath
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.BudgetReport
import io.github.dl4p1n.waypoint.budget.CategoryDetail
import io.github.dl4p1n.waypoint.budget.MerchantName
import io.github.dl4p1n.waypoint.budget.NetWorthTrend
import io.github.dl4p1n.waypoint.budget.PaymentAppAnswers
import io.github.dl4p1n.waypoint.budget.PaymentAppRepayment
import io.github.dl4p1n.waypoint.budget.RepaymentQuestion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import io.github.dl4p1n.waypoint.budget.PurchaseSearch
import io.github.dl4p1n.waypoint.budget.ReportSection
import io.github.dl4p1n.waypoint.budget.SavingsPlan
import io.github.dl4p1n.waypoint.budget.SpendingOutcomes
import io.github.dl4p1n.waypoint.budget.SpendingRow
import io.github.dl4p1n.waypoint.budget.WaitItem
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.panelRow
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.format.DateTimeFormatter
import java.util.Locale
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetState
import io.github.dl4p1n.waypoint.budget.BudgetText
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDateTime

private val readyAt = DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a", Locale.US)

fun monthYear(month: LocalDate): String = BudgetText.monthYear(month)

/** The first day of [day]'s month. */
internal fun firstOfMonth(day: LocalDate): LocalDate = LocalDate(day.year, day.month, 1)

/** Report sections that belong on a page other than Balances. */
private val notBalances = setOf("THIS WEEK", "THIS MONTH", "UNTIL PAYDAY", "WAIT LIST", "COMING UP", "OTHER INCOME", "TRANSFERS")
private val paydaySections = setOf("UNTIL PAYDAY", "COMING UP", "TRANSFERS", "OTHER INCOME")
private const val MAX_ATTENTION = 3

// ---- Overview ----

internal fun LazyListScope.overview(state: BudgetState, actions: BudgetActions) {
  val page = state.page
  page.safeToSpend?.let { safe -> item(key = "hero") { Hero(Briefing.money(safe), page.safeToSpendReason, page.heroNote) } }
  page.staleBalances?.let { item(key = "stale") { QuietLine(it, Modifier.padding(bottom = 12.dp)) } }

  // A new budget would otherwise be a blank page, so it offers a few ways in, each one a tap away.
  val hasCaps = page.categories.any { (it.monthlyCents ?: 0) > 0 }
  if (!hasCaps && page.accounts.isEmpty()) item(key = "setup") { SetupPanel(state, actions) }

  // Payment app money waiting for an answer, then the last few weeks' answers, which can be changed.
  page.repayments.forEach { question -> item(key = "repayment-${question.repayment.key}") { RepaymentCard(question, actions) } }
  if (page.answeredRepayments.isNotEmpty()) {
    item(key = "answered-heading") { Heading("Answered lately") }
    page.answeredRepayments.forEachIndexed { at, money -> item(key = "answered-${money.key}") { AnsweredRow(money, actions, first = at == 0) } }
  }

  val attention = BudgetReport.attention(page.report).map(BudgetReport::shortAttention).take(MAX_ATTENTION)
  if (attention.isNotEmpty()) {
    item(key = "attention") { Heading("Worth a look") }
    attention.forEachIndexed { index, line -> item(key = "attention-$index") { Callout(line) } }
  }

  val week = page.thisMonth.filter { (it.weekCapCents ?: 0) > 0 || ((it.weekCents ?: 0) > 0 && it.weekCapCents == 0L) }
  if (week.isNotEmpty()) {
    item(key = "week") { Heading("Left this week") }
    week.forEachIndexed { at, detail -> item(key = "week-${detail.name}") { CapRow(detail.name, detail.weekCapCents ?: 0, detail.weekCents ?: 0, actions, state, first = at == 0) } }
  }
  val month = page.thisMonth.filter { it.period == BudgetPeriod.Month && ((it.capCents ?: 0) > 0 || (it.monthCents > 0 && it.capCents == 0L)) }
  if (month.isNotEmpty()) {
    item(key = "month") { Heading("Left this month") }
    month.forEachIndexed { at, detail -> item(key = "month-${detail.name}") { CapRow(detail.name, detail.capCents ?: 0, detail.monthCents, actions, state, first = at == 0) } }
  }

  page.goal?.let { goal ->
    item(key = "goal") {
      Heading("Savings goal")
      Column(Modifier.margins()) {
        Row(Modifier.fillMaxWidth()) {
          Text("${Briefing.money(maxOf(goal.savedCents, 0))} of ${Briefing.money(goal.goal.targetCents)} saved", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
          goal.goal.by?.let { Text("by ${BudgetText.short(it)}", style = MaterialTheme.typography.bodyLarge) }
        }
        FillBar(goal.fill, WaypointTheme.colors.school)
        Text(SavingsPlan.pace(goal, state.today), style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(top = 6.dp))
      }
    }
  }

  page.tip?.let { tip ->
    item(key = "tip") {
      Column(Modifier.margins().padding(top = 20.dp).fillMaxWidth().background(WaypointTheme.colors.surface).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text("One thing to try", style = MaterialTheme.typography.titleSmall, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(bottom = 5.dp))
        Text(tip, style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

@Composable
private fun Hero(safe: String, reason: String?, note: String) {
  Column(Modifier.margins().padding(top = 8.dp, bottom = 20.dp).testTag(BudgetTags.SAFE)) {
    Text("Safe to spend today", style = MaterialTheme.typography.titleSmall, color = WaypointTheme.colors.secondaryText)
    Text(safe, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 44.sp, lineHeight = 52.sp), fontWeight = FontWeight.Light, modifier = Modifier.padding(top = 2.dp))
    // A bare $0.00 says nothing about why, so the reason goes right under it.
    reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(bottom = 4.dp)) }
    Text(note, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText)
  }
}

@Composable
private fun SetupPanel(state: BudgetState, actions: BudgetActions) {
  Column(Modifier.margins().padding(bottom = 20.dp).fillMaxWidth().background(WaypointTheme.colors.surface).padding(horizontal = 14.dp, vertical = 12.dp)) {
    Text("Start with one of these. Any of them is enough to begin.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 6.dp))
    LinkButton("Set a budget for a category, such as groceries", { actions.open(actions.forms.setCap(null)) })
    LinkButton("Add a balance, such as checking", { actions.open(actions.forms.setBalance()) })
    if (state.page.payForm == null) LinkButton("Tell me how you're paid", { actions.open(actions.forms.paySchedule()) })
  }
}

/**
 * Payment app money waiting for an answer, with three equal choices, as the PC's card: the surface with a money mark
 * at its start. Paid me back for what I bought shows the purchases it could be for, to pick one or more in order, then
 * Set the shares... opens a form with a share for each.
 */
@Composable
private fun RepaymentCard(question: RepaymentQuestion, actions: BudgetActions) {
  val colors = WaypointTheme.colors
  val money = question.repayment
  // A new answer (some of it shared out) starts the card afresh.
  var picking by remember(money.key, money.sharedCents) { mutableStateOf(false) }
  val picked = remember(money.key, money.sharedCents) { mutableStateListOf<Long>() }
  Column(
    Modifier.margins().padding(bottom = 6.dp).fillMaxWidth().background(colors.surface)
      .border(1.dp, colors.rule)
      .padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 11.dp)
      .testTag(BudgetTags.repayment(money.key))
  ) {
    Text(PaymentAppAnswers.ask(money), style = MaterialTheme.typography.bodyLarge)
    // Three equal answers, side by side where they fit, as the PC's wrap panel.
    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
      CardLink(PaymentAppAnswers.PAID_BACK_CHOICE, { picking = !picking }, Modifier.testTag(BudgetTags.repaymentChoice(money.key, PaymentAppAnswers.PAID_BACK)))
      CardLink(PaymentAppAnswers.INCOME_CHOICE, { actions.viewModel.run { countRepaymentAsIncome(money.key) } }, Modifier.testTag(BudgetTags.repaymentChoice(money.key, PaymentAppAnswers.INCOME)))
      CardLink(PaymentAppAnswers.MOVED_CHOICE, { actions.viewModel.run { clearRepayment(money.key) } }, Modifier.testTag(BudgetTags.repaymentChoice(money.key, PaymentAppAnswers.MOVED)))
    }
    Appear(picking) { Column {
      Text(
        if (question.candidates.isNotEmpty()) PaymentAppAnswers.PICK_PURCHASE else PaymentAppAnswers.NO_PURCHASE_FITS,
        style = MaterialTheme.typography.titleSmall,
        color = colors.secondaryText,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
      )
      question.candidates.forEach { candidate ->
        val isPicked = candidate.itemId in picked
        Text(
          PaymentAppAnswers.candidateLabel(candidate, isPicked),
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = if (isPicked) FontWeight.SemiBold else null,
          modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .selectable(selected = isPicked, role = Role.Checkbox) { if (!picked.remove(candidate.itemId)) picked.add(candidate.itemId) }
            .padding(vertical = 11.dp)
            .testTag(BudgetTags.candidate(money.key, candidate.itemId)),
        )
      }
      Appear(picked.isNotEmpty()) {
        CardLink(
          "Set the shares...",
          { actions.open(actions.forms.shares(money, picked.mapNotNull { id -> question.candidates.firstOrNull { it.itemId == id } })) },
          Modifier.padding(top = 4.dp).testTag(BudgetTags.shares(money.key)),
        )
      }
    } }
  }
}

/** A link inside a card, lined up with the card's words: no frame, secondary words, as the PC's LinkButton. */
@Composable
private fun CardLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
    color = WaypointTheme.colors.secondaryText,
    modifier = modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 12.dp),
  )
}

/**
 * An answered payment from the last few weeks, which Change asks about again. One kept on its purchase from before
 * answers could be changed has no Change: its money is in the purchase's own repaid amount, changed there.
 */
@Composable
private fun AnsweredRow(money: PaymentAppRepayment, actions: BudgetActions, first: Boolean = true) {
  Row(Modifier.fillMaxWidth().panelRow(first).padding(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(PaymentAppAnswers.answered(money), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 4.dp))
    if (PaymentAppAnswers.canChange(money)) {
      LinkButton(
        "Change",
        { actions.viewModel.run { reopenRepayment(money.key) } },
        Modifier.padding(start = 12.dp).semantics { contentDescription = PaymentAppAnswers.changeName(money) }.testTag(BudgetTags.change(money.key)),
      )
    }
  }
}

/** A line worth a look: the surface, with a 2 dp mark at its start. */
@Composable
private fun Callout(text: String) {
  Box(Modifier.margins().padding(bottom = 4.dp).fillMaxWidth().background(WaypointTheme.colors.surface).border(1.dp, WaypointTheme.colors.rule)) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
  }
}

/** A category at a glance: how much is left of its week or month cap. Tap or hold it for its menu. */
@Composable
private fun CapRow(name: String, cap: Long, spent: Long, actions: BudgetActions, state: BudgetState, first: Boolean = true) {
  val colors = WaypointTheme.colors
  var menu by remember { mutableStateOf(false) }
  val over = spent > cap
  val left = if (over) "${Briefing.money(spent - cap)} over" else "${Briefing.money(cap - spent)} left"
  Box {
    Column(
      Modifier.fillMaxWidth().panelRow(first).menuOnHold(onClick = null, onHold = { menu = true }, clickLabel = "More").padding(horizontal = 14.dp, vertical = 10.dp).semantics { contentDescription = "$name, $left" }
    ) {
      Row(Modifier.fillMaxWidth()) {
        Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(left, style = MaterialTheme.typography.bodyLarge, fontWeight = if (over) FontWeight.Bold else null)
      }
      FillBar(if (cap > 0) (spent.toDouble() / cap).coerceIn(0.0, 1.0) else 1.0, if (over) colors.urgent else colors.school)
    }
    EntryMenu(menu, actions.categoryMenu(state.page.categories.firstOrNull { it.name == name }, name)) { menu = false }
  }
}

// ---- Balances ----

internal fun LazyListScope.balances(state: BudgetState) {
  val page = state.page
  val isCurrent = state.month >= firstOfMonth(state.today)
  val monthEnd = if (isCurrent) state.today else state.month.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
  if (!isCurrent && page.cardsAtMonthEnd.isNotEmpty()) {
    item(key = "cards-heading") { Heading("Cards on ${BudgetText.short(monthEnd)}") }
    page.cardsAtMonthEnd.forEachIndexed { index, row -> item(key = "cards-$index") { ReportLine(row.label, row.value, row.flagged) } }
  }
  if (!isCurrent) {
    item(key = "past") { QuietLine("Only card balances are kept by month.", Modifier.padding(top = 4.dp, bottom = 8.dp), size = 13) }
    return
  }

  val sections = page.report.filter { it.title !in notBalances && it.rows.isNotEmpty() }
  reportSections(sections, prefix = "balances")
  if (sections.isEmpty()) item(key = "none") { QuietLine("No balances yet. Use + and Set a balance.", Modifier.padding(top = 8.dp)) }

  val line = NetWorthTrend.line(page.trend)
  if (line.isNotEmpty() && page.accounts.isNotEmpty()) {
    item(key = "trend") {
      Heading("Net worth, last 90 days")
      TrendLine(line, Modifier.margins().padding(bottom = 4.dp))
    }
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
    drawPath(path, stroke, style = Stroke(width = width, join = StrokeJoin.Round))
  }
}

// ---- Purchases ----

internal fun LazyListScope.purchases(state: BudgetState, viewModel: BudgetViewModel, actions: BudgetActions) {
  val page = state.page
  val search = state.search.trim()
  item(key = "search") {
    WaypointField(
      value = state.search,
      onValueChange = viewModel::search,
      placeholder = "Search purchases",
      modifier = Modifier.margins().fillMaxWidth().padding(bottom = 10.dp).semantics { contentDescription = "Search purchases" }.testTag(BudgetTags.SEARCH),
    )
  }
  val spent = page.month.sumOf { it.monthCents }
  val planned = page.month.sumOf { it.capCents ?: 0 }
  item(key = "total") { QuietLine("${Briefing.money(spent)} spent of ${Briefing.money(planned)} budgeted", Modifier.padding(bottom = 12.dp), size = 13) }

  // Purchases with no category count against no cap, so the page says how many there are and how to file them.
  val unfiled = page.month.filter { it.name == BudgetMath.UNCATEGORIZED_LABEL }.sumOf { it.rows.size }
  if (unfiled > 0 && search.isEmpty()) {
    item(key = "unfiled") {
      Text(
        if (unfiled == 1) "1 purchase needs a category. Use its ⋯ button under Uncategorized and choose Change category."
        else "$unfiled purchases need a category. Use the ⋯ button on one under Uncategorized and choose Change category.",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.margins().padding(bottom = 12.dp),
      )
    }
  }

  val shown = page.month.map { detail -> detail to detail.rows.filter { PurchaseSearch.matches(it, search) } }.filter { it.second.isNotEmpty() }
  shown.forEach { (detail, rows) ->
    val open = search.isNotEmpty() || detail.name in state.expanded
    item(key = "category-${detail.name}") { CategoryHeader(detail, open, viewModel, actions, state) }
    if (open) rows.sortedByDescending { it.date }.forEach { row -> item(key = "purchase-${row.id}") { PurchaseRow(row, actions, state) } }
  }
  if (shown.isEmpty()) {
    item(key = "none") { QuietLine(if (search.isNotEmpty()) "No purchases match \"$search\" this month." else "No purchases this month.", Modifier.padding(top = 4.dp)) }
  }
}

/** A category's line: tap to open its purchases, hold for its menu. Bold when it's over. */
@Composable
private fun CategoryHeader(detail: CategoryDetail, open: Boolean, viewModel: BudgetViewModel, actions: BudgetActions, state: BudgetState) {
  var menu by remember { mutableStateOf(false) }
  val summary = detail.capCents?.let { "${Briefing.money(detail.monthCents)} of ${Briefing.money(it)}" } ?: Briefing.money(detail.monthCents)
  val weight = if (detail.isOver) FontWeight.Bold else null
  Box {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .menuOnHold(onClick = { viewModel.toggle(detail.name) }, onHold = { menu = true }, clickLabel = if (open) "Close" else "Open")
        .margins()
        .semantics { contentDescription = "${detail.name}, $summary" }
        .testTag(BudgetTags.category(detail.name)),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.width(28.dp)) { Chevron(if (open) 90f else 0f, WaypointTheme.colors.secondaryText, Modifier.size(14.dp)) }
      Text(detail.name, style = MaterialTheme.typography.bodyLarge, fontWeight = weight, modifier = Modifier.weight(1f))
      Text(summary, style = MaterialTheme.typography.bodyLarge, fontWeight = weight)
    }
    EntryMenu(menu, actions.categoryMenu(state.page.categories.firstOrNull { it.name == detail.name }, detail.name)) { menu = false }
  }
}

/** One purchase: the merchant and amount, then its day and where it came from, and ⋯ for its menu. */
@Composable
private fun PurchaseRow(row: SpendingRow, actions: BudgetActions, state: BudgetState) {
  val colors = WaypointTheme.colors
  var menu by remember { mutableStateOf(false) }
  val title = if (row.oneOff) "${MerchantName.clean(row.title)} (one-off)" else MerchantName.clean(row.title)
  val amount = if (row.reimbursedCents > 0) "${Briefing.money(row.netCents)} after repayment" else Briefing.money(row.amountCents)
  val day = BudgetText.short(row.date)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).menuOnHold(onClick = null, onHold = { menu = true }).padding(start = PageMarginsInner, end = 4.dp).testTag(BudgetTags.purchase(row.id)),
    verticalAlignment = Alignment.Top,
  ) {
    // The text sits 6 dp down from the row's top (56 dp row, 44 dp of text), so the ⋯ lines up with the title and amount line.
    Column(Modifier.weight(1f).padding(vertical = 6.dp).semantics(mergeDescendants = true) {}) {
      Row {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(amount, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
      }
      Text("$day  ·  ${row.source}", style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Box(Modifier.offset(y = (-6).dp)) {
      MoreButton(onClick = { menu = true }, description = "More for this purchase", modifier = Modifier.testTag(BudgetTags.purchaseMore(row.id)))
      EntryMenu(menu, actions.purchaseMenu(row, state.page.categories)) { menu = false }
    }
  }
}

/** Purchases sit under their category, a little in from the page's edge. */
private val PageMarginsInner = 40.dp

// ---- Until payday ----

internal fun LazyListScope.payday(state: BudgetState, actions: BudgetActions) {
  val page = state.page
  val headline = BudgetForms.headline(page.payLine)
  val how = BudgetForms.details(page.payLine)
  item(key = "pay-line") { Text(headline, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.margins().padding(bottom = 4.dp)) }
  if (page.payForm != null) item(key = "got-paid") { LinkButton("I got paid", { actions.open(actions.forms.gotPaid()) }, modifier = Modifier.padding(start = 8.dp)) }
  if (how.isNotEmpty()) item(key = "how") { HowItsWorkedOut(how) }
  reportSections(page.report.filter { it.title in paydaySections }, underTitle = BudgetSection.Payday.title, prefix = "payday")
}

@Composable
private fun HowItsWorkedOut(text: String) {
  var open by remember { mutableStateOf(false) }
  Column {
    Row(Modifier.padding(start = PageMargins.Start), verticalAlignment = Alignment.CenterVertically) {
      Chevron(if (open) 90f else 0f, WaypointTheme.colors.secondaryText, Modifier.size(12.dp))
      LinkButton("How this is worked out", { open = !open })
    }
    Appear(open) { QuietLine(text, Modifier.padding(bottom = 10.dp), size = 13) }
  }
}

// ---- Spending review ----

internal fun LazyListScope.review(state: BudgetState, viewModel: BudgetViewModel) {
  val page = state.page
  val sections = listOf(page.review, BudgetReport.topMerchants(page.month), SpendingOutcomes.forPage(page.outcomes ?: ReportSection("", emptyList())))
    .filter { it.rows.isNotEmpty() }
  reportSections(sections, underTitle = BudgetSection.Review.title, prefix = "review")
  if (sections.isEmpty()) item(key = "none") { QuietLine("Nothing to review yet.") }
  item(key = "patterns") { LinkButton("Look for patterns", viewModel::lookForPatterns, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) }
  state.patterns?.let { lines -> item(key = "pattern-lines") { QuietLine(if (lines.isEmpty()) "Nothing stands out yet." else lines.joinToString("\n")) } }
}

// ---- Monthly summary ----

internal fun LazyListScope.summary(state: BudgetState) {
  reportSections(state.page.summary, prefix = "summary")
}

// ---- Waiting purchases ----

internal fun LazyListScope.waiting(state: BudgetState, actions: BudgetActions) {
  val page = state.page
  item(key = "wait-top") { Box(Modifier.height(8.dp)) }
  page.waitList.forEachIndexed { at, item -> item(key = "wait-${item.id}") { WaitRowView(item, state.now, actions, first = at == 0) } }
  if (page.waitList.isEmpty()) item(key = "none") { QuietLine("Nothing is waiting. Use + to park a purchase for a day or two.", Modifier.padding(top = 4.dp)) }
  item(key = "hours") { LinkButton("New waits last ${page.defaultWaitHours} hours. Change...", { actions.open(actions.forms.waitHours()) }, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) }
}

@Composable
private fun WaitRowView(item: WaitItem, now: LocalDateTime, actions: BudgetActions, first: Boolean = true) {
  var menu by remember { mutableStateOf(false) }
  val ready = item.readyAt <= now
  val whenText = if (ready) "Ready to decide. Use its ⋯ button to choose Bought it or Let it go." else "Ready ${item.readyAt.toJavaLocalDateTime().format(readyAt)}"
  val details = item.reason?.takeIf { it.isNotEmpty() }?.let { "$whenText  ·  $it" } ?: whenText
  Row(Modifier.fillMaxWidth().panelRow(first).menuOnHold(onClick = null, onHold = { menu = true }).padding(start = 14.dp, end = 2.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
      Text(item.description, style = MaterialTheme.typography.bodyLarge, fontWeight = if (ready) FontWeight.SemiBold else null)
      Text(details, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText)
    }
    Text(Briefing.money(item.priceCents), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
    Box {
      MoreButton(onClick = { menu = true }, description = "More for ${item.description}", modifier = Modifier.testTag(BudgetTags.waitMore(item.id)))
      EntryMenu(menu, actions.waitMenu(item)) { menu = false }
    }
  }
}

/** A drawn chevron, pointing right at 0 degrees, so it keeps its size in every font. */
@Composable
internal fun Chevron(degrees: Float, color: Color, modifier: Modifier = Modifier.size(16.dp)) {
  // It turns as its section opens or closes.
  val turned = calmFloat(degrees)
  Canvas(modifier.rotate(turned)) {
    val path = Path().apply {
      moveTo(size.width * 0.32f, size.height * 0.12f)
      lineTo(size.width * 0.72f, size.height * 0.5f)
      lineTo(size.width * 0.32f, size.height * 0.88f)
    }
    drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}
