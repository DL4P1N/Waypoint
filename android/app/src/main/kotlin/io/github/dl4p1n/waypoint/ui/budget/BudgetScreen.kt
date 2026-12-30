package io.github.dl4p1n.waypoint.ui.budget

import io.github.dl4p1n.waypoint.ui.common.reducedMotion
import io.github.dl4p1n.waypoint.ui.common.Motion
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.mutableStateMapOf
import io.github.dl4p1n.waypoint.nav.ChipRow
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.calmFloat
import io.github.dl4p1n.waypoint.ui.common.rememberViewEntrance
import io.github.dl4p1n.waypoint.ui.common.entering
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.budget.BudgetCategory
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.MerchantName
import io.github.dl4p1n.waypoint.budget.SpendingRow
import io.github.dl4p1n.waypoint.budget.WaitItem
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.SquareButton
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetState
import kotlinx.serialization.Serializable

/** Test tags, so UI tests find the Budget page's parts the way TalkBack does. */
object BudgetTags {
  const val LIST = "budget-list"
  const val ADD = "budget-add"
  const val SAFE = "budget-safe"
  const val SEARCH = "budget-search"
  const val AFFORD = "budget-afford"
  const val IMPORT = "budget-import"

  fun section(section: BudgetSection) = "budget-section-${section.name}"

  fun addChoice(choice: AddChoice) = "budget-add-${choice.name}"

  fun category(name: String) = "budget-category-$name"

  fun purchase(id: Long) = "budget-purchase-$id"

  fun purchaseMore(id: Long) = "budget-purchase-more-$id"

  fun waitMore(id: Long) = "budget-wait-more-$id"

  fun repayment(key: String) = "budget-repayment-$key"

  fun repaymentChoice(key: String, answer: String) = "budget-repayment-$answer-$key"

  fun candidate(key: String, itemId: Long) = "budget-candidate-$key-$itemId"

  fun shares(key: String) = "budget-shares-$key"

  fun change(key: String) = "budget-change-$key"
}

/** The + menu's bank file import, in the PC's words (its Budget page's button and tray menu). */
const val IMPORT_LABEL = "Import card or bank CSV..."

/** A purchase Find anywhere opened: Purchases in its month, with its category open. */
@Serializable data class BudgetPurchase(val id: Long) : NavKey

/** Budget's own screens: a purchase from Find. */
fun EntryProviderScope<NavKey>.budgetEntries() {
  entry<BudgetPurchase> { key -> BudgetScreen(found = key.id) }
}

/** The Budget page, wired to the app's data. */
@Composable
fun BudgetScreen(found: Long? = null) {
  val app = WaypointApp.of(LocalContext.current)
  val budget = viewModel { BudgetViewModel(app.budget, found) }
  // The section a tapped notification asked for. A purchase Find opened has a screen of its own, which stays as it is.
  val asked by app.budgetSection.collectAsStateWithLifecycle()
  if (found == null) {
    LaunchedEffect(asked) {
      asked?.let {
        budget.select(it)
        app.budgetSection.value = null
      }
    }
  }
  BudgetRoute(budget)
}

/**
 * The budget, one section at a time, as the PC's BudgetView: the sections of its left column in a row at the top,
 * the month where the month matters, "Can I afford this?", and + with the PC's forms. Everything is worked out on
 * the phone.
 */
@Composable
fun BudgetRoute(viewModel: BudgetViewModel) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val colors = WaypointTheme.colors
  var form by remember { mutableStateOf<FormSpec?>(null) }
  var adding by remember { mutableStateOf(false) }
  val forms = BudgetForms(state, viewModel)
  val actions = BudgetActions(viewModel, forms, open = { form = it })
  val resolver = LocalContext.current.applicationContext.contentResolver
  val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> viewModel.importFiles(uris, resolver) }

  PageScaffold(
    title = state.section.title,
    actions = {
      Box {
        SquareButton(onClick = { adding = true }, icon = R.drawable.ic_add, description = "Add to Budget", modifier = Modifier.padding(end = PageMargins.End - 4.dp).testTag(BudgetTags.ADD))
        // Wide enough for "Import card or bank CSV..." whole, which the menu would otherwise cut short.
        WaypointMenu(expanded = adding, onDismissRequest = { adding = false }, modifier = Modifier.widthIn(min = 264.dp)) {
          AddChoice.entries.forEach { choice ->
            WaypointMenuItem(choice.label, onClick = {
              adding = false
              val opened = forms.open(choice)
              if (opened != null) form = opened else if (choice == AddChoice.Limit) viewModel.say(BudgetOps.NO_CARDS_FOR_LIMIT)
            }, modifier = Modifier.testTag(BudgetTags.addChoice(choice)))
          }
          WaypointMenuDivider()
          WaypointMenuItem(IMPORT_LABEL, onClick = {
            adding = false
            // Android's own file picker: no storage permission, and only the files picked are read.
            importer.launch(arrayOf("text/csv", "text/*"))
          }, modifier = Modifier.testTag(BudgetTags.IMPORT))
        }
      }
    },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      AppearWith(state.bar) { bar ->
        UndoBar(message = bar.text, action = if (bar.undo != null) "Undo" else null, onAction = { viewModel.undo(bar) }, onClose = viewModel::closeBar)
      }
      // Another section or month fades up in place of the last; rows coming and going within one fade and fold.
      val view = rememberViewEntrance(if (state.loaded) state.section to state.month else null)
      LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag(BudgetTags.LIST), contentPadding = PaddingValues(bottom = 32.dp)) {
        item(key = "sections") { SectionPicker(state, viewModel::select) }
        if (state.section.hasMonth) item(key = "month") { Box(calmItem()) { MonthSwitcher(state, viewModel) } }
        item(key = "actions") {
          Row(calmItem().margins().padding(top = 4.dp, bottom = 8.dp)) {
            SecondaryButton("Can I afford this?", { form = forms.afford() }, quiet = true, modifier = Modifier.testTag(BudgetTags.AFFORD))
          }
        }
        if (state.loaded) {
          entering(view) {
            when (state.section) {
              BudgetSection.Overview -> overview(state, actions)
              BudgetSection.Balances -> balances(state)
              BudgetSection.Purchases -> purchases(state, viewModel, actions)
              BudgetSection.Payday -> payday(state, actions)
              BudgetSection.Review -> review(state, viewModel)
              BudgetSection.Summary -> summary(state)
              BudgetSection.Waiting -> waiting(state, actions)
            }
          }
        }
      }
    }
  }

  form?.let { spec ->
    BudgetFormDialog(spec, state.today, onDone = { reply ->
      form = null
      viewModel.formDone(reply)
    }, onDismiss = { form = null })
  }
  // A bank file whose dates read both ways. Closing it leaves that file out.
  val unclear = state.unclearDates
  if (unclear != null) {
    val spec = remember(unclear) { forms.dateOrder(unclear) }
    BudgetFormDialog(spec, state.today, onDone = {}, onDismiss = { viewModel.answerDates(null) })
  }
  // A card file that doesn't show whether its amounts are purchases or refunds. Closing it leaves that file out.
  val unclearMinus = state.unclearMinus
  if (unclearMinus != null) {
    val spec = remember(unclearMinus) { forms.minus(unclearMinus) }
    BudgetFormDialog(spec, state.today, onDone = {}, onDismiss = { viewModel.answerMinus(null) })
  }
}

/** What the page's rows and menus can do, each the same change or form as on the PC. */
class BudgetActions(val viewModel: BudgetViewModel, val forms: BudgetForms, val open: (FormSpec) -> Unit) {
  fun categoryMenu(category: BudgetCategory?, name: String): List<MenuEntry> = buildList {
    if (category != null) {
      add(
        if (category.period == BudgetPeriod.Week) MenuEntry("Watch by the month") { viewModel.run { setPeriod(category.name, "month") } }
        else MenuEntry("Watch by the week") { viewModel.run { setPeriod(category.name, "week") } }
      )
      add(MenuEntry("Rename") { open(forms.renameCategory(category.name)) })
      add(MenuEntry("Set budget") { open(forms.setCap(category.name)) })
    }
    add(MenuEntry("Copy name", copy = name))
  }

  fun purchaseMenu(purchase: SpendingRow, categories: List<BudgetCategory>): List<MenuEntry> = buildList {
    val others = categories.filter { it.name != purchase.category }.map { category -> MenuEntry(category.name) { viewModel.run { categorizePurchase(purchase.id, category.name) } } }
    if (others.isNotEmpty()) add(MenuEntry("Change category", children = others))
    // Changing one purchase leaves the merchant's others alone. Moving them all, and teaching the merchant, is its
    // own entry that names the merchant, and what it says back counts how many moved.
    if (categories.isNotEmpty()) {
      add(MenuEntry(BudgetOps.everyLabel(purchase.title), children = categories.map { category -> MenuEntry(category.name) { viewModel.run { categorizeMerchant(purchase.id, category.name) } } }))
    }
    add(
      if (purchase.oneOff) MenuEntry("Count against budgets again") { viewModel.run { markPurchaseOneOff(purchase.id, false) } }
      else MenuEntry("Mark one-off") { viewModel.run { markPurchaseOneOff(purchase.id, true) } }
    )
    if (purchase.netCents > 0) add(MenuEntry("Record repayment") { open(forms.recordRepayment(purchase)) })
    if (purchase.reimbursedCents > 0) add(MenuEntry(BudgetOps.TAKE_BACK_REPAYMENT) { viewModel.run { takeBackRepayment(purchase.id) } })
    add(MenuEntry("Copy merchant", copy = MerchantName.clean(purchase.title)))
    add(MenuEntry("Delete", deletes = true) { viewModel.delete(purchase) })
  }

  /** Bought it settles the wait, then offers the purchase, the same as typing "I bought it" does. */
  fun waitMenu(item: WaitItem): List<MenuEntry> = listOf(
    MenuEntry("Bought it") {
      viewModel.run { resolveWaitItem(item.id, BudgetOps.BOUGHT) }
      open(forms.addExpense(item.description, item.priceCents))
    },
    MenuEntry("Let it go") { viewModel.run { resolveWaitItem(item.id, BudgetOps.SKIPPED) } },
    MenuEntry("Copy", copy = item.description),
  )
}

/** One line of a row's menu. [children] makes it open another menu, as the PC's submenus do. */
class MenuEntry(val label: String, val children: List<MenuEntry> = emptyList(), val copy: String? = null, val deletes: Boolean = false, val action: () -> Unit = {})

/** A row's menu: square, the surface, a rule frame. A line with children shows them in its place. */
@Composable
fun EntryMenu(expanded: Boolean, entries: List<MenuEntry>, onDismiss: () -> Unit) {
  val context = LocalContext.current
  var shown by remember(entries) { mutableStateOf<MenuEntry?>(null) }
  WaypointMenu(expanded = expanded, onDismissRequest = {
    shown = null
    onDismiss()
  }) {
    val list = shown?.children ?: entries
    list.forEach { entry ->
      if (entry.deletes) WaypointMenuDivider()
      WaypointMenuItem(if (entry.children.isNotEmpty()) "${entry.label}  ›" else entry.label, onClick = {
        when {
          entry.children.isNotEmpty() -> shown = entry
          else -> {
            shown = null
            onDismiss()
            entry.copy?.let { copy(context, it) }
            entry.action()
          }
        }
      })
    }
  }
}

private fun copy(context: Context, text: String) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(text, text))
}

fun Modifier.margins(): Modifier = padding(start = PageMargins.Start, end = PageMargins.End)

/** The PC's left column, as one row of choices to swipe along. */
@Composable
private fun SectionPicker(state: BudgetState, onPick: (BudgetSection) -> Unit) {
  val scroll = rememberScrollState()
  val margin = with(LocalDensity.current) { PageMargins.Start.roundToPx() }
  val places = remember { mutableStateMapOf<BudgetSection, IntRange>() }
  val reduce = reducedMotion()
  val place = places[state.section]
  LaunchedEffect(state.section, place, scroll.viewportSize) {
    if (place == null) return@LaunchedEffect
    val to = ChipRow.scrollTo(margin + place.first, margin + place.last, margin, scroll.value, scroll.viewportSize, scroll.maxValue)
    if (to != null) if (reduce) scroll.scrollTo(to) else scroll.animateScrollTo(to, Motion.calm())
  }
  Row(
    Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup().padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    BudgetSection.entries.forEach { section ->
      val selected = state.section == section
      val placed = Modifier.onPlaced { places[section] = it.positionInParent().x.roundToInt().let { x -> x..(x + it.size.width) } }
      ChoiceChip(
        section.label(state.page.waitList.size),
        selected = selected,
        onClick = { onPick(section) },
        modifier = placed.testTag(BudgetTags.section(section)),
      )
    }
  }
}

@Composable
private fun MonthSwitcher(state: BudgetState, viewModel: BudgetViewModel) {
  val colors = WaypointTheme.colors
  val canGoOn = state.canGoForward
  Row(Modifier.margins().fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = viewModel::previousMonth, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text), modifier = Modifier.semantics { contentDescription = "Previous month" }) {
      Chevron(180f, colors.text, Modifier.size(18.dp))
    }
    Text(
      monthYear(state.month),
      style = MaterialTheme.typography.headlineSmall.copy(fontSize = 17.sp),
      modifier = Modifier.padding(horizontal = 8.dp),
    )
    if (canGoOn) {
      IconButton(onClick = viewModel::nextMonth, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text), modifier = Modifier.semantics { contentDescription = "Next month" }) {
        Chevron(0f, colors.text, Modifier.size(18.dp))
      }
    }
  }
}

// ---- Rows shared by the sections ----

/** A quiet heading over a group, in sentence case, as the PC's SectionHeading. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.titleSmall, color = WaypointTheme.colors.secondaryText, modifier = modifier.margins().padding(top = 16.dp, bottom = 8.dp))
}

/** A line of a report: what it is, and its figure at the end, in bold when it's flagged. */
@Composable
fun ReportLine(label: String, value: String, flagged: Boolean) {
  val weight = if (flagged) FontWeight.Bold else null
  Row(Modifier.margins().fillMaxWidth().padding(vertical = 4.dp)) {
    Text(label, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.text, fontWeight = weight, modifier = Modifier.weight(1f))
    if (value.isNotEmpty()) Text(value, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.text, fontWeight = weight, modifier = Modifier.padding(start = 12.dp))
  }
}

/** A quiet line in secondary text. */
@Composable
fun QuietLine(text: String, modifier: Modifier = Modifier, size: Int = 14) {
  Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = size.sp), color = WaypointTheme.colors.secondaryText, modifier = modifier.margins())
}

/** A thin bar of how much of something is used: rule behind, [color] for the part used. */
@Composable
fun FillBar(fill: Double, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
  Box(modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp).background(WaypointTheme.colors.rule)) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(calmFloat(fill.toFloat().coerceIn(0f, 1f))).background(color))
  }
}

/** A row that opens its menu on a long press, as a right-click does on the PC, and on [onClick] when given. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.menuOnHold(onClick: (() -> Unit)?, onHold: () -> Unit, clickLabel: String? = null): Modifier =
  combinedClickable(onClickLabel = clickLabel, role = Role.Button, onLongClickLabel = "More", onLongClick = onHold, onClick = onClick ?: onHold)

internal fun LazyListScope.reportSections(sections: List<io.github.dl4p1n.waypoint.budget.ReportSection>, underTitle: String? = null, prefix: String) {
  sections.filter { it.rows.isNotEmpty() }.forEachIndexed { index, section ->
    val heading = io.github.dl4p1n.waypoint.core.budget.Headings.sentence(section.title)
    if (heading.isNotEmpty() && !heading.equals(underTitle, ignoreCase = true)) item(key = "$prefix-heading-$index") { Heading(heading) }
    section.rows.forEachIndexed { row, line -> item(key = "$prefix-$index-$row") { ReportLine(line.label, line.value, line.flagged) } }
  }
}
