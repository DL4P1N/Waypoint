package io.github.dl4p1n.waypoint.composeapp.budget

import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.mutableStateMapOf
import io.github.dl4p1n.waypoint.nav.ChipRow
import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.budget.BudgetCategory
import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetState
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.budget.MerchantName
import io.github.dl4p1n.waypoint.budget.SpendingRow
import io.github.dl4p1n.waypoint.budget.WaitItem
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BottomSheet
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOptionLine
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PlusGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words

/** The + menu's bank file import, in the PC's words (its Budget page's button and tray menu). */
const val IMPORT_LABEL = "Import card or bank CSV..."

/**
 * Budget on the iPhone, the Android app's Budget screen in the iPhone's look: the PC's left column as a row of
 * choices to swipe along (Overview, Balances, Purchases, Until payday, Spending review, Monthly summary, Waiting
 * purchases), the month where the month matters, "Can I afford this?", and + with the PC's forms and its bank file
 * import. Overview leads with the figures strip (safe to spend today, left this week), asks about payment app money
 * (what was it? It always asks), then what's worth a look, what's left of each category, the savings goal and one
 * thing to try. Each change says what it did in the bar at the bottom, with Undo where it can be taken back. All of it
 * is worked out on the phone by the shared [BudgetModel]; bank rows only come through sync. [picker] is the phone's
 * file picker for the + menu's bank file import; without one, the import says to use the PC.
 */
@Composable
fun BudgetScreen(model: BudgetModel, topBar: PageBar, picker: StatementPicker? = null) {
  val state by model.state.collectAsState()
  val colors = WaypointTheme.colors
  var form by remember { mutableStateOf<FormSpec?>(null) }
  var adding by remember { mutableStateOf(false) }
  var menu by remember { mutableStateOf<EntryRequest?>(null) }
  val forms = BudgetForms(state, model)
  // What the bar said is about this visit to the page; Budget's model lives as long as the app, so it goes with the page.
  DisposableEffect(model) { onDispose { model.closeBar() } }
  val actions = BudgetActions(model, forms, open = { form = it }, menu = { menu = it })

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar("Budget") { SquareButton("Add to Budget", { adding = true }) { PlusGlyph() } }
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 32.dp)) {
        item(key = "title") { PageTitle(state.section.title) }
        item(key = "sections") { SectionPicker(state, model::select) }
        if (state.section.hasMonth) item(key = "month") { MonthSwitcher(state, model) }
        item(key = "afford") {
          Row(Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp, bottom = 4.dp)) {
            OutlinedButton("Can I afford this?", { form = forms.afford() }, small = true)
          }
        }
        if (state.loaded) {
          when (state.section) {
            BudgetSection.Overview -> overview(state, actions)
            BudgetSection.Balances -> balances(state)
            BudgetSection.Purchases -> purchases(state, model, actions)
            BudgetSection.Payday -> payday(state, actions)
            BudgetSection.Review -> review(state, model)
            BudgetSection.Summary -> summary(state)
            BudgetSection.Waiting -> waiting(state, actions)
          }
        }
      }
      Appearing(state.bar) { bar -> UndoBar(bar.text, if (bar.undo != null) "Undo" else null, onAction = { model.undo(bar) }, onClose = model::closeBar) }
    }

    ActionMenu(
      adding,
      onClose = { adding = false },
      heading = "Add to Budget",
      options =
        AddChoice.entries.map { choice ->
          MenuOption(choice.label, {
            val opened = forms.open(choice)
            if (opened != null) form = opened else if (choice == AddChoice.Limit) model.say(BudgetOps.NO_CARDS_FOR_LIMIT)
          })
        } + MenuOption(IMPORT_LABEL, { if (picker != null) picker.pick { files -> model.importFiles(files) } else model.say(IMPORT_ON_THE_PC) }, startsGroup = true),
    )
    EntrySheet(menu, onClose = { menu = null })
    BudgetFormDialog(
      form,
      state.today,
      onDone = { reply ->
        form = null
        model.formDone(reply)
      },
      onDismiss = { form = null },
    )
    // A bank file whose dates read both ways. Closing it leaves that file out.
    val unclear = state.unclearDates
    BudgetFormDialog(
      remember(unclear) { unclear?.let(forms::dateOrder) },
      state.today,
      onDone = {},
      onDismiss = { model.answerDates(null) },
    )
    // A card file that doesn't show whether its amounts are purchases or refunds. Closing it leaves that file out.
    val unclearMinus = state.unclearMinus
    BudgetFormDialog(
      remember(unclearMinus) { unclearMinus?.let(forms::minus) },
      state.today,
      onDone = {},
      onDismiss = { model.answerMinus(null) },
    )
  }
}

/** Said when the phone can't pick files: bank files go in on the PC, and come over through sync. */
const val IMPORT_ON_THE_PC = "Import bank files on the PC. What it reads comes over through sync."

/** What the page's rows and menus can do, each the same change or form as on the PC and the Android app. */
class BudgetActions(val model: BudgetModel, val forms: BudgetForms, val open: (FormSpec) -> Unit, val menu: (EntryRequest) -> Unit) {
  fun categoryMenu(category: BudgetCategory?, name: String): List<MenuEntry> = buildList {
    if (category != null) {
      add(
        if (category.period == BudgetPeriod.Week) MenuEntry("Watch by the month") { model.run { setPeriod(category.name, "month") } }
        else MenuEntry("Watch by the week") { model.run { setPeriod(category.name, "week") } }
      )
      add(MenuEntry("Rename") { open(forms.renameCategory(category.name)) })
      add(MenuEntry("Set budget") { open(forms.setCap(category.name)) })
    }
    add(MenuEntry("Copy name", copy = name))
  }

  fun purchaseMenu(purchase: SpendingRow, categories: List<BudgetCategory>): List<MenuEntry> = buildList {
    val others = categories.filter { it.name != purchase.category }.map { category -> MenuEntry(category.name) { model.run { categorizePurchase(purchase.id, category.name) } } }
    if (others.isNotEmpty()) add(MenuEntry("Change category", children = others))
    // Changing one purchase leaves the merchant's others alone. Moving them all, and teaching the merchant, is its
    // own entry that names the merchant, and what it says back counts how many moved.
    if (categories.isNotEmpty()) {
      add(MenuEntry(BudgetOps.everyLabel(purchase.title), children = categories.map { category -> MenuEntry(category.name) { model.run { categorizeMerchant(purchase.id, category.name) } } }))
    }
    add(
      if (purchase.oneOff) MenuEntry("Count against budgets again") { model.run { markPurchaseOneOff(purchase.id, false) } }
      else MenuEntry("Mark one-off") { model.run { markPurchaseOneOff(purchase.id, true) } }
    )
    if (purchase.netCents > 0) add(MenuEntry("Record repayment") { open(forms.recordRepayment(purchase)) })
    if (purchase.reimbursedCents > 0) add(MenuEntry(BudgetOps.TAKE_BACK_REPAYMENT) { model.run { takeBackRepayment(purchase.id) } })
    add(MenuEntry("Copy merchant", copy = MerchantName.clean(purchase.title)))
    add(MenuEntry("Delete", deletes = true) { model.delete(purchase) })
  }

  /** Bought it settles the wait, then offers the purchase, the same as typing "I bought it" does. */
  fun waitMenu(item: WaitItem): List<MenuEntry> =
    listOf(
      MenuEntry("Bought it") {
        model.run { resolveWaitItem(item.id, BudgetOps.BOUGHT) }
        open(forms.addExpense(item.description, item.priceCents))
      },
      MenuEntry("Let it go") { model.run { resolveWaitItem(item.id, BudgetOps.SKIPPED) } },
      MenuEntry("Copy", copy = item.description),
    )

  fun showCategoryMenu(categories: List<BudgetCategory>, name: String) = menu(EntryRequest(name, categoryMenu(categories.firstOrNull { it.name == name }, name)))

  fun showPurchaseMenu(row: SpendingRow, categories: List<BudgetCategory>) =
    menu(EntryRequest("${MerchantName.clean(row.title)}, ${BudgetText.money(row.amountCents)}", purchaseMenu(row, categories)))

  fun showWaitMenu(item: WaitItem) = menu(EntryRequest(item.description, waitMenu(item)))
}

/** One line of a row's menu. [children] makes it open another list in its place, as the PC's submenus do. */
class MenuEntry(val label: String, val children: List<MenuEntry> = emptyList(), val copy: String? = null, val deletes: Boolean = false, val action: () -> Unit = {})

/** A row's menu as it opens: what it's for, and its lines. */
class EntryRequest(val heading: String, val entries: List<MenuEntry>)

/**
 * A row's menu as the iPhone's action sheet at the bottom: its heading, a line per entry (Delete red, under a rule),
 * and Cancel. A line with children shows them in its place, as Android's dropdown does.
 */
@Composable
private fun BoxScope.EntrySheet(request: EntryRequest?, onClose: () -> Unit) {
  @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
  var shown by remember(request) { mutableStateOf<MenuEntry?>(null) }
  BottomSheet(request, onClose, heading = { asked -> shown?.label ?: asked.heading }) { asked ->
    // A line's children crossfade in, in its place.
    Changing(shown) { opened ->
      Column {
        val list = opened?.children ?: asked.entries
        list.forEach { entry ->
          if (entry.deletes) Rule()
          MenuOptionLine(MenuOption(if (entry.children.isNotEmpty()) "${entry.label}  ›" else entry.label, {}, danger = entry.deletes)) {
            if (entry.children.isNotEmpty()) {
              shown = entry
            } else {
              onClose()
              entry.copy?.let { clipboard.setText(AnnotatedString(it)) }
              entry.action()
            }
          }
        }
      }
    }
    Rule()
    MenuOptionLine(MenuOption("Cancel", onClose)) { onClose() }
    Spacer(Modifier.height(4.dp))
  }
}

/** The PC's left column, as one row of choices to swipe along; the one showing is kept in view. */
@Composable
private fun SectionPicker(state: BudgetState, onPick: (BudgetSection) -> Unit) {
  val scroll = rememberScrollState()
  val margin = with(LocalDensity.current) { PageMargins.Start.roundToPx() }
  val places = remember { mutableStateMapOf<BudgetSection, IntRange>() }
  val place = places[state.section]
  LaunchedEffect(state.section, place, scroll.viewportSize) {
    if (place == null) return@LaunchedEffect
    val to = ChipRow.scrollTo(margin + place.first, margin + place.last, margin, scroll.value, scroll.viewportSize, scroll.maxValue)
    if (to != null) scroll.animateScrollTo(to, Motion.calm())
  }
  Row(
    Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup().padding(start = PageMargins.Start, end = PageMargins.End, top = 14.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    BudgetSection.entries.forEach { section ->
      val selected = state.section == section
      val placed = Modifier.onPlaced { places[section] = it.positionInParent().x.roundToInt().let { x -> x..(x + it.size.width) } }
      ChoiceChip(section.label(state.page.waitList.size), selected = selected, onClick = { onPick(section) }, modifier = placed)
    }
  }
}

/** ‹ December 2026 ›, the › only up to this month. */
@Composable
private fun MonthSwitcher(state: BudgetState, model: BudgetModel) {
  Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start - 12.dp, end = PageMargins.End, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    LinkButton("‹", model::previousMonth, description = "Previous month")
    Words(
      BudgetText.monthYear(state.month),
      WaypointTheme.type.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
      Modifier.padding(horizontal = 4.dp).semantics { heading() },
      maxLines = 1,
    )
    Reveal(state.canGoForward, sideways = true) { LinkButton("›", model::nextMonth, description = "Next month") }
  }
}

/** A drawn chevron, pointing right at 0 degrees, so it keeps its size in every font. */
@Composable
internal fun Chevron(degrees: Float, color: Color, modifier: Modifier = Modifier.size(14.dp)) {
  // It turns as its part opens or closes.
  val turned by animateFloatAsState(degrees, Motion.calm(Motion.ROW), label = "chevron")
  Canvas(modifier.rotate(turned)) {
    val path =
      Path().apply {
        moveTo(size.width * 0.32f, size.height * 0.12f)
        lineTo(size.width * 0.72f, size.height * 0.5f)
        lineTo(size.width * 0.32f, size.height * 0.88f)
      }
    drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Square, join = StrokeJoin.Miter))
  }
}
