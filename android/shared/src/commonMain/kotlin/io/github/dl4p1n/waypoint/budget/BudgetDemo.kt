package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlinx.datetime.LocalDate

/**
 * A made-up budget around [BudgetStore.now] for a test launch's screenshots (the iPhone's -waypointBudgetDemo launch
 * argument): a monthly budget, three categories (one watched by the week), a checking account, a card and a cushion
 * at made-up banks, a few purchases this month, a pay schedule, a bill, a savings goal, a waiting purchase, and one
 * payment from the made-up payment app that still asks what it was, so Overview shows safe to spend, what's left, the
 * question, and the bar its dot. Everything goes in through [BudgetStore.change], the same writes the page makes; the
 * monthly budget and the payment, which the phone can't make, are written as sync would bring them. Nothing here is
 * anyone's real data.
 */
object BudgetDemo {
  const val CHECKING = "Northwind checking"
  const val CARD = "Contoso card"
  const val CUSHION = "Lucerne cushion"
  const val PAYER = "Jordan"
  const val PAYMENT_KEY = PaymentAppExports.KEY_PREFIX + "made-up-1"
  const val MONTHLY_BUDGET_CENTS = 90_000L

  suspend fun putIn(store: BudgetStore) {
    val today = store.now().date
    val first = today.withDayOfMonth(1)
    // Days earlier this month; one that would be last month is left out, so early in a month there's still some to spend.
    fun daysAgo(days: Long): LocalDate? = today.minusDays(days).takeIf { it >= first }

    store.change { addCategory("Groceries", 40_000, BudgetPeriod.Month) }
    store.change { addCategory("Eating out", 26_000, BudgetPeriod.Week) }
    store.change { addCategory("Fun", 8_000, BudgetPeriod.Month) }

    store.change { addAccount(CHECKING, AccountKind.Checking, 124_000) }
    store.change { addAccount(CARD, AccountKind.Card, 34_250) }
    store.change { addAccount(CUSHION, AccountKind.Cushion, 85_000) }
    store.change { setCardLimit(CARD, 200_000) }

    daysAgo(3)?.let { day -> store.change { addExpense("Made-up market", 6_245, "Groceries", day) } }
    daysAgo(1)?.let { day -> store.change { addExpense("Fabrikam grocers", 3_180, "Groceries", day) } }
    store.change { addExpense("Corner café", 2_400, "Eating out", today) }
    daysAgo(5)?.let { day -> store.change { addExpense("Made-up cinema", 1_400, "Fun", day) } }

    store.change { setPaySchedule("biweekly", emptyList(), 98_000, today.plusDays(5)) }
    store.change { setBill("Phone bill", 4_500, BudgetOps.BILL_MONTHLY, listOf("20"), null, null) }
    store.change { setSavingsGoal(150_000, today.plusDays(120)) }
    store.change { addWait("Headphones", 8_000, "48", "The old pair broke") }

    // As sync brings them from the PC: the monthly budget safe to spend is worked out from (set on the PC), and a
    // payment the PC read from the made-up payment app (Tailspin Pay), half the café.
    store.change {
      OpResult(
        OpReply(""),
        listOf(
          BudgetWrite.SetPreference(BudgetBook.MONTHLY_BUDGET_KEY, MONTHLY_BUDGET_CENTS.toString()),
          BudgetWrite.AddRepayment(RepaymentRow(PAYMENT_KEY, PAYER, 1_200, "Lunch", today.toString())),
        ),
      )
    }
  }
}
