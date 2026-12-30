package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.budget.AccountKind
import io.github.dl4p1n.waypoint.budget.BankProfiles
import io.github.dl4p1n.waypoint.budget.BudgetAccount
import io.github.dl4p1n.waypoint.budget.BudgetCategory
import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.BudgetState
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.budget.CardDay
import io.github.dl4p1n.waypoint.budget.DateOrder
import io.github.dl4p1n.waypoint.budget.DateOrderUnclear
import io.github.dl4p1n.waypoint.budget.MinusUnclear
import io.github.dl4p1n.waypoint.budget.MerchantName
import io.github.dl4p1n.waypoint.budget.OpReply
import io.github.dl4p1n.waypoint.budget.PaymentAppAnswers
import io.github.dl4p1n.waypoint.budget.PaymentAppRepayment
import io.github.dl4p1n.waypoint.budget.RepaymentCandidate
import io.github.dl4p1n.waypoint.budget.SpendingRow
import io.github.dl4p1n.waypoint.composeapp.ui.MoneyText
import io.github.dl4p1n.waypoint.core.money.Decimal
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus

/** The + menu's entries, in the PC's order, each with the form it opens. */
enum class AddChoice(val label: String) {
  Expense("Expense"),
  Income("Income"),
  Wait("Waiting purchase"),
  Balance("Set a balance"),
  Limit("Set a card limit"),
  Category("Category"),
  Cap("Set a budget"),
  Pay("Pay schedule"),
  Bill("Bill"),
  Goal("Savings goal"),
  Score("Credit score"),
}

/**
 * The Budget page's forms, the Android app's BudgetForms word for word (each as the PC's BudgetView builds it): the
 * same fields, labels, buttons and checks, and Save makes the same change through the shared BudgetOps. They start from
 * what the page last read ([state]).
 */
class BudgetForms(private val state: BudgetState, private val vm: BudgetModel) {
  private val page = state.page
  private val today = state.today

  /** The form a + menu entry opens, or null when it can't open yet, such as Set a card limit with no card. */
  fun open(choice: AddChoice): FormSpec? =
    when (choice) {
      AddChoice.Expense -> addExpense()
      AddChoice.Income -> addIncome()
      AddChoice.Wait -> addWait()
      AddChoice.Balance -> setBalance()
      AddChoice.Limit -> setLimit()
      AddChoice.Category -> addCategory()
      AddChoice.Cap -> setCap(null)
      AddChoice.Pay -> paySchedule()
      AddChoice.Bill -> bill()
      AddChoice.Goal -> savingsGoal()
      AddChoice.Score -> creditScore()
    }

  /** A purchase. Left alone, the category comes from the merchant's rule the way a typed purchase's does. */
  fun addExpense(title: String = "", cents: Long? = null): FormSpec {
    val categories = page.categories.map { FormChoice(it.name, it.name) }
    val fields = buildList {
      add(TextBox("title", "What it was, such as Target", title))
      add(TextBox("amount", "Amount, such as 12.50", money(cents), money = true))
      if (categories.isNotEmpty()) add(ChoiceBox("category", "Category", listOf(FormChoice(PICK_AUTOMATICALLY, "")) + categories, ""))
      add(DateBox("date", "Date", today, quick = true))
    }
    return FormSpec("New expense", "Add", fields) { values ->
      vm.submit { addExpense(values.text("title"), values.cents("amount"), if (categories.isNotEmpty()) values.choice("category") as String? else null, values.date("date")) }
    }
  }

  fun addIncome(): FormSpec =
    FormSpec(
      "New income",
      "Add",
      listOf(
        NoteLine("For money outside your paycheck. Your paycheck goes in Pay schedule."),
        TextBox("source", "Where it came from, such as tutoring"),
        TextBox("amount", "Amount, such as 120", money = true),
      ),
    ) { values -> vm.submit { addIncome(values.text("source"), values.cents("amount")) } }

  fun addWait(): FormSpec =
    FormSpec(
      "New waiting purchase",
      "Add",
      listOf(
        TextBox("name", "What you want, such as headphones"),
        TextBox("price", "Price, such as 80", money = true),
        TextBox("hours", "Hours to wait", page.defaultWaitHours.toString(), number = true, label = "Hours to wait"),
        TextBox("reason", "Why you want it, optional"),
      ),
    ) { values -> vm.submit { addWait(values.text("name"), values.cents("price"), values.text("hours"), values.text("reason")) } }

  /** Asks whether a bank file's dates put the day or the month first, when nothing settles it. */
  fun dateOrder(file: DateOrderUnclear): FormSpec = FormSpec(
    DateOrderUnclear.QUESTION,
    "Import",
    listOf(
      NoteLine(file.describe()),
      ChoiceBox("first", "Comes first", listOf(DateOrder.DayFirst, DateOrder.MonthFirst).map { FormChoice(file.label(it), it) }),
    ),
  ) { values ->
    vm.answerDates(values.choice("first") as? DateOrder)
    null
  }

  /** Asks whether a card file's amounts are purchases or refunds, about one of its rows, when nothing settles it. */
  fun minus(file: MinusUnclear): FormSpec = FormSpec(
    MinusUnclear.QUESTION,
    "Import",
    listOf(
      NoteLine(file.describe()),
      ChoiceBox("kind", MinusUnclear.ASKED, listOf(FormChoice(MinusUnclear.PURCHASE, true), FormChoice(MinusUnclear.REFUND, false))),
    ),
  ) { values ->
    vm.answerMinus(values.choice("kind") as? Boolean)
    null
  }

  /** The same as typing "I got paid": it counts the paycheck expected around today until the export shows it. */
  fun gotPaid(): FormSpec =
    FormSpec(
      "I got paid",
      "Count it",
      listOf(
        TextBox("amount", "Amount, if it wasn't the usual", money = true),
        NoteLine("It counts until the bank export shows the real deposit, so the money is only counted once."),
      ),
    ) { values -> vm.submit { confirmPayTyped(values.cents("amount")) } }

  fun waitHours(): FormSpec =
    FormSpec(
      "How long new waits last",
      "Save",
      listOf(TextBox("hours", "Hours to wait", page.defaultWaitHours.toString(), number = true, label = "Hours to wait")),
    ) { values -> vm.submit { setDefaultWaitHours(values.text("hours")) } }

  fun addCategory(): FormSpec =
    FormSpec(
      "New category",
      "Add",
      listOf(
        TextBox("name", "Name, such as Fun"),
        TextBox("cap", "Monthly budget, optional", money = true),
        ChoiceBox("period", "Watched", listOf(FormChoice("By the month", BudgetPeriod.Month), FormChoice("By the week", BudgetPeriod.Week))),
      ),
    ) { values -> vm.submit { addCategory(values.text("name"), values.cents("cap"), values.choice("period") as? BudgetPeriod ?: BudgetPeriod.Month) } }

  /** The main paycheck's schedule, or a one-off deposit. It starts on the schedule already saved. */
  fun paySchedule(): FormSpec {
    val current = page.payForm
    fun pattern(values: FormValues) = values.choice("pattern") as? String ?: ""
    val fields = buildList {
      // With no schedule yet the line says to add one here, which is what's already open.
      if (current != null) add(NoteLine(headline(page.payLine)))
      current?.hourlyRate?.let {
        add(NoteLine("Paychecks are estimated from your shifts at ${BudgetText.money(it.multiply(Decimal.of(100)).toLong())} an hour. The amount below is used for a pay period with no shifts."))
      }
      current?.calendarThrough?.let { add(NoteLine("Saving here replaces your pay calendar, which runs through ${BudgetText.short(it)}.")) }
      add(
        ChoiceBox(
          "pattern",
          "How often",
          listOf(
            FormChoice("Weekly", "weekly"),
            FormChoice("Every other week", "biweekly"),
            FormChoice("Twice a month", "twice_monthly"),
            FormChoice("Monthly", "monthly"),
            FormChoice("One deposit", ONCE),
          ),
          current?.pattern,
        )
      )
      val monthDays = if (current?.pattern == "twice_monthly") current.days.joinToString(" and ") else ""
      add(TextBox("days", "Days of the month, such as 1 and 15", monthDays, visibleWhen = { pattern(it) == "twice_monthly" }))
      add(DateBox("next", "Next payday", current?.next ?: today, visibleWhen = { pattern(it) != "twice_monthly" }))
      add(TextBox("name", "Where it's from, such as tax refund", visibleWhen = { pattern(it) == ONCE }))
      add(TextBox("amount", "Amount, such as 600", money(current?.cents), money = true))
    }
    return FormSpec("Pay schedule", "Save", fields) { values ->
      val next = values.date("next")
      if (pattern(values) == ONCE) {
        vm.submit { addExpectedDeposit(values.text("name").ifEmpty { null }, values.cents("amount"), next) }
      } else {
        val days = if (pattern(values) == "twice_monthly") digits.findAll(values.text("days")).map { it.value }.toList() else emptyList()
        vm.submit { setPaySchedule(pattern(values), days, values.cents("amount"), next) }
      }
    }
  }

  /** A bill with an amount, so the forecast and "Can I afford this?" count it. The same name changes that bill. */
  fun bill(): FormSpec {
    val bills = page.bills
    val cards = page.accounts.filter { it.kind == AccountKind.Card }
    fun removing(values: FormValues) = bills.isNotEmpty() && values.choice("action") == REMOVE
    fun often(values: FormValues) = values.choice("often") as? String ?: BudgetOps.BILL_MONTHLY
    val fields = buildList {
      if (bills.isNotEmpty()) add(NoteLine(page.billsLine))
      if (bills.isNotEmpty()) {
        add(ChoiceBox("action", "Do", listOf(FormChoice("Add or change a bill", CHANGE), FormChoice("Remove a bill", REMOVE))))
        add(ChoiceBox("bill", "Bill", bills.map { FormChoice(it, it) }, visibleWhen = ::removing))
      }
      add(TextBox("name", "Name, such as phone bill", visibleWhen = { !removing(it) }))
      add(TextBox("amount", "Amount, such as 45", money = true, visibleWhen = { !removing(it) }))
      add(
        ChoiceBox(
          "often",
          "How often",
          listOf(
            FormChoice("Monthly", BudgetOps.BILL_MONTHLY),
            FormChoice("Weekly", BudgetOps.BILL_WEEKLY),
            FormChoice("Every other week", BudgetOps.BILL_BIWEEKLY),
            FormChoice("Once", BudgetOps.BILL_ONCE),
          ),
          visibleWhen = { !removing(it) },
        )
      )
      add(TextBox("day", "Day of the month, such as 12", number = true, visibleWhen = { !removing(it) && often(it) == BudgetOps.BILL_MONTHLY }))
      add(DateBox("next", "Next due", today, visibleWhen = { !removing(it) && often(it) != BudgetOps.BILL_MONTHLY }))
      if (cards.isNotEmpty()) {
        // The form doesn't know a bill until it's saved, so with some already kept it starts on leaving a bill's card alone.
        val same = if (bills.isNotEmpty()) listOf(FormChoice("No change (a new bill: Checking)", true)) else emptyList()
        add(ChoiceBox("account", "Paid from", same + FormChoice("Checking", "") + cards.map { FormChoice(it.name, it.name) }, visibleWhen = { !removing(it) }))
      }
    }
    return FormSpec("Bill", "Save", fields) { values ->
      if (removing(values)) {
        vm.submit { removeBill(values.choice("bill") as? String) }
      } else {
        val monthly = often(values) == BudgetOps.BILL_MONTHLY
        val days = if (monthly) digits.findAll(values.text("day")).map { it.value }.toList() else emptyList()
        if (monthly && days.isEmpty()) {
          OpReply("What day of the month is it due?", true)
        } else {
          // None keeps a changed bill's card, so Checking is said outright when it was picked.
          val account = (values.choice("account") as? String)?.ifEmpty { BudgetOps.BILL_FROM_CHECKING }
          vm.submit { setBill(values.text("name"), values.cents("amount"), often(values), days, if (monthly) null else values.date("next"), account) }
        }
      }
    }
  }

  /** The savings goal "Can I afford this?" keeps on track. The date is optional. */
  fun savingsGoal(): FormSpec {
    val goal = page.savingsGoal
    fun reach(values: FormValues) = values.choice("when") as? String ?: DATED
    val reachChoices = listOf(FormChoice("By a date", DATED), FormChoice("Whenever", UNDATED)) + if (goal == null) emptyList() else listOf(FormChoice("Remove the goal", REMOVE))
    return FormSpec(
      "Savings goal",
      "Save",
      listOfNotNull(
        if (goal != null) NoteLine(page.goalLine) else null,
        ChoiceBox("when", "Reach it", reachChoices, if (goal != null && goal.by == null) UNDATED else DATED),
        TextBox("amount", "How much, such as 500", money(goal?.targetCents), money = true, visibleWhen = { reach(it) != REMOVE }),
        DateBox("by", "By", goal?.by ?: today.plus(3, DateTimeUnit.MONTH), visibleWhen = { reach(it) == DATED }),
      ),
    ) { values ->
      when (reach(values)) {
        REMOVE -> vm.submit { clearSavingsGoal() }
        DATED -> vm.submit { setSavingsGoal(values.cents("amount"), values.date("by")) }
        else -> vm.submit { setSavingsGoal(values.cents("amount"), null) }
      }
    }
  }

  /** A credit score as the user saw it. Nothing is looked up. */
  fun creditScore(): FormSpec =
    FormSpec(
      "New credit score",
      "Add",
      listOf(
        TextBox("score", "Score, such as 720", number = true),
        TextBox("source", "Where you saw it, such as a credit app"),
        DateBox("date", "Date", today),
        TextBox("note", "Note, optional"),
      ),
    ) { values -> vm.submit { addCreditScore(values.text("score"), values.text("source"), values.date("date"), values.text("note").ifEmpty { null }) } }

  /** Can I afford this? It always answers, so the form stays open for another amount. */
  fun afford(): FormSpec {
    val cards = page.accounts.filter { it.kind == AccountKind.Card }
    val fields = buildList {
      add(TextBox("amount", "Price, such as 45", money = true))
      if (cards.isNotEmpty()) add(ChoiceBox("card", "Paying with", listOf(FormChoice("Checking or debit", "")) + cards.map { FormChoice(it.name, it.name) }))
    }
    return FormSpec("Can I afford this?", "Check", fields, cancel = "Close") { values ->
      val card = if (cards.isNotEmpty()) (values.choice("card") as? String)?.ifEmpty { null } else null
      vm.ask { checkAffordable(values.cents("amount"), card) }
    }
  }

  /** Brought up to date, so a card shows the same balance here as on the page. A new account can be added here too. */
  fun setBalance(): FormSpec {
    // An account that shouldn't be there, such as one typed by mistake or a closed card, is removed here too.
    val accounts = page.currentAccounts
    fun removing(values: FormValues) = accounts.isNotEmpty() && values.choice("action") == REMOVE
    fun isNew(values: FormValues) = !removing(values) && values.choice("account") == NEW_ACCOUNT
    val listed = accounts.map { FormChoice("${it.name}  ·  ${BudgetText.money(it.balanceCents)}", it.name) }
    val fields = buildList {
      if (accounts.isNotEmpty()) add(ChoiceBox("action", "Do", listOf(FormChoice("Set a balance", CHANGE), FormChoice("Remove an account", REMOVE))))
      add(ChoiceBox("account", "Account", listed + FormChoice("A new account", NEW_ACCOUNT), visibleWhen = { !removing(it) }))
      if (accounts.isNotEmpty()) add(ChoiceBox("gone", "Account", listed, visibleWhen = ::removing))
      add(TextBox("name", "Name, such as ${BankProfiles.current.checkingName ?: "Checking"}", visibleWhen = ::isNew))
      add(
        ChoiceBox(
          "kind",
          "Kind",
          listOf(FormChoice("Checking", AccountKind.Checking), FormChoice("Credit card", AccountKind.Card), FormChoice("Cushion", AccountKind.Cushion), FormChoice("Savings", AccountKind.Savings)),
          AccountKind.Checking,
          visibleWhen = ::isNew,
        )
      )
      add(TextBox("amount", "Balance now, such as 400", money = true, visibleWhen = { !removing(it) }))
    }
    return FormSpec(if (accounts.isEmpty()) "Add a balance" else "Set a balance", "Save", fields) { values ->
      if (removing(values)) {
        vm.submit { removeAccount(values.choice("gone") as? String) }
      } else {
        val picked = values.choice("account") as? String
        vm.submit { setBalanceForm(picked?.takeIf { it != NEW_ACCOUNT }, isNew(values), values.text("name"), values.choice("kind") as? AccountKind, values.cents("amount")) }
      }
    }
  }

  /** A card's credit limit, which the card's share of it is worked out from. Null with no card yet. */
  fun setLimit(): FormSpec? {
    val cards = page.currentAccounts.filter { it.kind == AccountKind.Card }
    if (cards.isEmpty()) return null
    return FormSpec(
      "Set a card limit",
      "Save",
      listOf(
        ChoiceBox("card", "Card", cards.map { FormChoice(limitLabel(it), it.name) }, cards[0].name),
        TextBox("amount", "Limit, such as 2000", money = true),
        TextBox("close", "Closing day of the month, such as 21, optional", number = true),
        TextBox("autopay", "Autopay day of the month, such as 15, optional", number = true),
        NoteLine(CardDay.FORM_NOTE),
      ),
    ) { values -> vm.submit { setCardLimit(values.choice("card") as? String, values.cents("amount"), values.text("close"), values.text("autopay")) } }
  }

  /**
   * The shares for the purchases picked: each filled up to what's left on it, in the order picked, to change before
   * saving. When they don't cover the whole payment, the rest is said too: earned or given, or my own money moved.
   */
  fun shares(money: PaymentAppRepayment, picked: List<RepaymentCandidate>): FormSpec {
    val split = PaymentAppAnswers.split(money.leftCents, picked.map { it.itemId to it.leftCents }).toMap()
    val fields = buildList {
      picked.forEachIndexed { i, candidate ->
        val name = "${candidate.title}, up to ${BudgetText.money(candidate.leftCents)}"
        add(TextBox("share$i", name, money(split[candidate.itemId] ?: 0), money = true, label = name))
      }
      add(
        ChoiceBox(
          "rest",
          "If some is left, the rest was",
          listOf(FormChoice(PaymentAppAnswers.INCOME_CHOICE, PaymentAppAnswers.INCOME), FormChoice(PaymentAppAnswers.MOVED_CHOICE, PaymentAppAnswers.MOVED)),
        )
      )
      add(NoteLine("The shares can add up to ${BudgetText.money(money.leftCents)} or less."))
    }
    return FormSpec("What ${money.payer}'s ${BudgetText.money(money.leftCents)} paid back", "Save", fields) { values ->
      val shares = picked.mapIndexed { i, candidate -> candidate.itemId to (values.cents("share$i") ?: 0L) }
      vm.submit { sharePayment(money.key, shares, values.choice("rest") as? String) }
    }
  }

  /** Set a budget. With no categories yet, it's a new category instead. */
  fun setCap(category: String?): FormSpec {
    if (page.categories.isEmpty()) return addCategory()
    return FormSpec(
      "Set a budget",
      "Save",
      listOf(
        ChoiceBox("category", "Category", page.categories.map { FormChoice(capLabel(it), it.name) }, category),
        TextBox("amount", "Monthly amount, such as 320", money = true),
        NoteLine("A weekly category's week budget comes from its monthly amount."),
      ),
    ) { values -> vm.submit { setCap(values.choice("category") as? String, values.cents("amount")) } }
  }

  fun renameCategory(name: String): FormSpec =
    FormSpec("Rename category", "Rename", listOf(TextBox("name", "New name", name, label = "New name"))) { values ->
      val newName = values.text("name")
      when {
        newName.isEmpty() -> OpReply("It needs a name.", true)
        newName == name -> null
        else -> vm.submit { renameCategory(name, newName) }
      }
    }

  fun recordRepayment(purchase: SpendingRow): FormSpec =
    FormSpec(
      "Repaid on ${MerchantName.clean(purchase.title)}",
      "Save",
      listOf(
        NoteLine("${BudgetText.money(purchase.netCents)} of ${BudgetText.money(purchase.amountCents)} is still unrepaid."),
        TextBox("amount", "Amount paid back", money(purchase.netCents), money = true, label = "Amount paid back"),
      ),
    ) { values -> vm.submit { recordRepayment(purchase.id, values.cents("amount")) } }

  companion object {
    const val PICK_AUTOMATICALLY = "Pick automatically"
    private const val ONCE = "once"
    private const val CHANGE = "change"
    private const val REMOVE = "remove"
    private const val DATED = "dated"
    private const val UNDATED = "undated"
    private const val NEW_ACCOUNT = "+new account"
    private val digits = Regex("\\d+")

    /** A money box's starting text: "12.50", or nothing. */
    fun money(cents: Long?): String = cents?.let(MoneyText::show) ?: ""

    /** A card as Set a card limit lists it, with its limit and days when it has them. */
    fun limitLabel(card: BudgetAccount): String = listOfNotNull(
      card.name,
      card.limitCents?.let { "${BudgetText.money(it)} limit" },
      card.closeDay?.let { "closes on the ${BudgetText.ordinal(it)}" },
      card.autopayDay?.let { "autopay on the ${BudgetText.ordinal(it)}" },
    ).joinToString("  ·  ")

    fun capLabel(category: BudgetCategory): String = category.monthlyCents?.let { "${category.name}  ·  ${BudgetText.money(it)}" } ?: category.name

    /** A reply's first part, before its first blank line. */
    fun headline(text: String): String = text.indexOf("\n\n").let { if (it >= 0) text.substring(0, it) else text }

    /** What follows a reply's first blank line, which says how it was worked out. */
    fun details(text: String): String = text.indexOf("\n\n").let { if (it >= 0) text.substring(it + 2).trim() else "" }
  }
}
