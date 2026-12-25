using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>The Budget and History pages' own controls, which share Core methods with typing.</summary>
public sealed class BudgetControlsTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly DateOnly _today = DateOnly.FromDateTime(DateTime.Now);

    public BudgetControlsTests()
    {
        _database = new WaypointDatabase(_path);
        _database.SaveCategory(new BudgetCategory("Groceries", 22500));
        _database.SaveCategory(new BudgetCategory("Meals out", 8000));
        _database.SaveCategory(new BudgetCategory("Fun", 5000));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private SpendingRow Spend(string title, long cents, string category = "Fun", int daysAgo = 1)
    {
        var capture = _database.AddCapture(title);
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Expense, title, _today.AddDays(-daysAgo), cents, Category: category)]);
        return Row(title);
    }

    private SpendingRow Row(string title) => _database.GetSpending(_today.AddDays(-90), _today).Single(row => row.Title == title);

    [Fact]
    public void An_account_is_removed_from_the_budget_and_undo_puts_it_back_where_it_stood()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 90000, _today));
        var card = new BudgetAccount("Contoso Card", AccountKind.Card, 40000, _today, 200000, 9, 20, AlertCents: 150000);
        _database.SaveBudgetAccount(card);
        _database.SaveBudgetAccount(new BudgetAccount("Lucerne savings", AccountKind.Savings, 20000, _today));
        _database.SetBill("Streaming", 1500, null, ["12"], null, "Contoso Card", _today);
        _database.SetBill("Gym", 3000, null, ["3"], null, "contoso card", _today);
        _database.SetBill("Rent", 90000, null, ["1"], null, null, _today);
        _database.ImportTransactions("Contoso Card", [new(_today.AddDays(-2), "MADE UP DINER", 1800)]);
        var before = _database.GetBudgetAccounts().Single(account => account.Name == "Contoso Card");
        string[] FromChecking() => BudgetMath.Flows(_today, 40, _database.GetBills(), _database.GetBudgetAccounts())
            .Where(flow => !flow.IsCard).Select(flow => flow.Label).Distinct().Order().ToArray();
        Assert.Equal(["Rent"], FromChecking());

        var (reply, removed) = _database.RemoveAccount("contoso card", _today);

        // Only the balance goes: the purchase and the bills stay, and the bills are named since checking pays them now.
        Assert.Equal("Removed Contoso Card. Its purchases stay. Streaming and Gym now count against checking.", reply.Text);
        Assert.Equal(["Northwind Bank checking", "Lucerne savings"], _database.GetBudgetAccounts().Select(account => account.Name));
        Assert.Equal(1800, Row("MADE UP DINER").AmountCents);
        Assert.Equal(["Gym", "Rent", "Streaming"], FromChecking());

        Assert.Equal("Put Contoso Card back", _database.RestoreAccount(removed!).Text);
        Assert.Equal(["Northwind Bank checking", "Contoso Card", "Lucerne savings"], _database.GetBudgetAccounts().Select(account => account.Name));
        Assert.Equal(before, _database.GetBudgetAccounts().Single(account => account.Name == "Contoso Card"));
        // Undo twice adds nothing more.
        Assert.Equal("There's already an account called Contoso Card.", _database.RestoreAccount(removed!).Text);
        Assert.Equal(3, _database.GetBudgetAccounts().Count);
    }

    [Fact]
    public void Removing_an_account_asks_which_when_it_cant_tell()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 90000, _today));
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank savings", AccountKind.Savings, 20000, _today));

        Assert.Equal(new OpReply("Which account?", true), _database.RemoveAccount(" ", _today).Reply);
        Assert.Equal(new OpReply("There's no account called Elsewhere.", true), _database.RemoveAccount("Elsewhere", _today).Reply);
        Assert.Equal(new OpReply("Which account: Northwind Bank checking, Northwind Bank savings?", true), _database.RemoveAccount("northwind", _today).Reply);
        Assert.Equal(2, _database.GetBudgetAccounts().Count);
    }

    [Fact]
    public void Set_limit_on_the_budget_page_changes_that_cards_limit()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 60000, _today, 250000, 9, 3));

        var reply = _database.SetCardLimit("Contoso Card", 300000, _today);

        Assert.Equal(new OpReply("Contoso Card limit is now $3,000.00"), reply);
        Assert.Equal(300000, _database.GetBudgetAccounts().Single().LimitCents);
    }

    [Theory]
    [InlineData(null, 300000L, "Which card?")]
    [InlineData("  ", 300000L, "Which card?")]
    [InlineData("Contoso Card", null, "What's the card's limit?")]
    [InlineData("Contoso Card", 0L, "What's the card's limit?")]
    [InlineData("Contoso Card", -500L, "What's the card's limit?")]
    public void Set_limit_asks_for_what_it_needs_and_changes_nothing(string? card, long? cents, string asked)
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 60000, _today, 250000, 9, 3));

        Assert.Equal(new OpReply(asked, true), _database.SetCardLimit(card, cents, _today));
        Assert.Equal(250000, _database.GetBudgetAccounts().Single().LimitCents);
    }

    [Fact]
    public void Spending_rows_carry_the_purchase_id()
    {
        var first = Spend("TARGET #12", 2500);
        var second = Spend("TARGET 00099999", 4000);

        Assert.NotEqual(0, first.Id);
        Assert.NotEqual(first.Id, second.Id);
    }

    [Fact]
    public void A_deleted_purchase_leaves_the_budget_and_undo_brings_it_back()
    {
        var typed = Spend("Movie tickets", 1800);

        var deleted = _database.DeletePurchase(typed.Id, DateTime.Now);
        Assert.NotNull(deleted);
        Assert.DoesNotContain(_database.GetSpending(_today.AddDays(-90), _today), row => row.Id == typed.Id);
        Assert.Null(_database.DeletePurchase(typed.Id, DateTime.Now));

        _database.UndoDelete(deleted, DateTime.Now);
        Assert.Equal(1800, Row("Movie tickets").AmountCents);
    }

    [Fact]
    public void A_typed_expense_says_which_purchase_it_added_so_it_can_be_undone()
    {
        var reply = _database.AddExpense("Bowling", 2500, "Fun", _today, DateTime.Now);

        Assert.Equal(Row("Bowling").Id, reply.ItemId);
        Assert.NotNull(_database.DeletePurchase(reply.ItemId!.Value, DateTime.Now));
        Assert.DoesNotContain(_database.GetSpending(_today.AddDays(-90), _today), row => row.Title == "Bowling");
        Assert.Null(_database.AddExpense("", 2500, null, _today, DateTime.Now).ItemId);
    }

    [Fact]
    public void Only_purchases_can_be_deleted_from_the_budget()
    {
        var capture = _database.AddCapture("call mom");
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Task, "call mom", _today, null)]);
        var task = _database.GetOpenItems().Single(item => item.Title == "call mom");

        Assert.Null(_database.DeletePurchase(task.Id, DateTime.Now));
        Assert.Contains(_database.GetOpenItems(), item => item.Id == task.Id);
    }

    [Fact]
    public void A_deleted_import_stays_deleted_when_the_same_csv_or_alert_comes_again()
    {
        var charge = new ImportedTransaction(_today.AddDays(-2), "LUNCH SPOT", 1200);
        _database.ImportTransactions("Contoso Card", [charge]);
        var imported = Row("LUNCH SPOT");

        Assert.NotNull(_database.DeletePurchase(imported.Id, DateTime.Now));
        var again = _database.ImportTransactions("Contoso Card", [charge]);

        Assert.Equal(0, again.Added);
        Assert.DoesNotContain(_database.GetSpending(_today.AddDays(-90), _today), row => row.Title == "LUNCH SPOT");
    }

    [Fact]
    public void Changing_one_purchases_category_moves_only_that_purchase_and_teaches_nothing()
    {
        // Both clean to "Uber": a ride from months ago and the dinner being fixed now.
        var ride = Spend("UBER   TRIP", 1800, "Fun", daysAgo: 70);
        var dinner = Spend("UBER   EATS", 2400, "Fun");

        var reply = _database.CategorizePurchase(dinner.Id, "meals out");

        Assert.Equal(new OpReply("Moved this Uber purchase to Meals out"), reply);
        Assert.Equal("Meals out", Row(dinner.Title).Category);
        Assert.Equal("Fun", Row(ride.Title).Category);
        // Nothing was taught, so a later ride isn't filed as a meal out.
        Assert.Equal("Fun", Spend("UBER   POOL", 900).Category);
        Assert.Equal(new OpReply("Couldn't find that purchase"), _database.CategorizePurchase(987654, "Meals out"));
    }

    [Fact]
    public void Changing_the_category_for_every_one_of_a_merchant_moves_them_all_says_how_many_and_teaches_it()
    {
        var first = Spend("TARGET #12", 2500);
        Spend("TARGET 00099999", 4000, daysAgo: 70);
        Spend("Lantern Books", 1500);

        var (reply, _) = _database.CategorizeMerchant(first.Id, "groceries");

        Assert.Equal(new OpReply("Target now counts as Groceries (2 moved)"), reply);
        Assert.Equal(["Groceries", "Groceries", "Fun"], new[] { "TARGET #12", "TARGET 00099999", "Lantern Books" }.Select(title => Row(title).Category));
        // A later charge with a new store number follows the rule.
        Assert.Equal("Groceries", Spend("TARGET 00077777", 1200).Category);
    }

    [Fact]
    public void Undo_puts_each_purchase_and_the_merchants_rule_back_deleted_ones_too()
    {
        _database.SaveMerchantRule("target", "Fun");
        var first = Spend("TARGET #12", 2500, "Meals out");
        var second = Spend("TARGET 00099999", 4000, "Groceries", daysAgo: 70);
        var gone = Spend("TARGET #13", 900, "Meals out");
        foreach (var (purchase, category) in new[] { (first, "Meals out"), (second, "Groceries"), (gone, "Meals out") })
        {
            _database.CategorizePurchase(purchase.Id, category);
        }

        var deleted = _database.DeletePurchase(gone.Id, DateTime.Now);

        // The deleted one moves too, in case it's put back, but isn't counted: Budget doesn't show it.
        var (reply, moved) = _database.CategorizeMerchant(first.Id, "Fun");
        Assert.Equal("Target now counts as Fun (2 moved)", reply.Text);

        Assert.Equal("Target is back as it was", _database.UndoCategorizeMerchant(moved!).Text);
        _database.UndoDelete(deleted!, DateTime.Now);
        Assert.Equal(["Meals out", "Groceries", "Meals out"], new[] { "TARGET #12", "TARGET 00099999", "TARGET #13" }.Select(title => Row(title).Category));
        Assert.Equal("Fun", Spend("TARGET 00077777", 1200, "Groceries").Category);

        // A merchant with no rule before has none after, and one moved again since stays where it was put.
        var books = Spend("Lantern Books", 1500, "Groceries");
        var more = Spend("LANTERN BOOKS #4", 700, "Groceries");
        moved = _database.CategorizeMerchant(books.Id, "Fun").Moved;
        _database.CategorizePurchase(more.Id, "Meals out");
        _database.UndoCategorizeMerchant(moved!);
        Assert.Equal(["Groceries", "Meals out"], new[] { "Lantern Books", "LANTERN BOOKS #4" }.Select(title => Row(title).Category));
        Assert.Equal("Meals out", Spend("LANTERN BOOKS #9", 800, "Meals out").Category);
    }

    [Fact]
    public void A_typed_merchant_rule_doesnt_count_deleted_purchases_it_moves()
    {
        Spend("TARGET #12", 2500);
        _database.DeletePurchase(Spend("TARGET #13", 900).Id, DateTime.Now);

        Assert.Equal("Target now counts as Groceries (1 moved)", _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.Categorize, "Target", null, "groceries"), _today));
    }

    [Fact]
    public async Task A_typed_merchant_change_can_be_undone_as_the_menus_can()
    {
        Spend("TARGET #12", 2500, "Meals out");
        var gone = _database.DeletePurchase(Spend("TARGET #13", 900, "Fun").Id, DateTime.Now);
        CaptureOutcome? said = null;
        var service = new CaptureService(_database, new Sorter(new CaptureResult([], BudgetOps: [new BudgetOp(BudgetOpKind.Categorize, "Target", null, "groceries")])));
        service.Sorted += outcome => said = outcome;
        service.Capture("Target was groceries");
        await service.ProcessPendingAsync();

        Assert.Equal("Groceries", Row("TARGET #12").Category);
        var moved = Assert.Single(said!.Moved!);
        Assert.Equal("Target is back as it was", _database.UndoCategorizeMerchant(moved).Text);

        _database.UndoDelete(gone!, DateTime.Now);
        Assert.Equal(["Meals out", "Fun"], new[] { "TARGET #12", "TARGET #13" }.Select(title => Row(title).Category));
        Assert.Equal("Meals out", Spend("TARGET #14", 800, "Meals out").Category);
    }

    private sealed class Sorter(CaptureResult result) : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) => Task.FromResult<CaptureResult?>(result);
    }

    [Fact]
    public void A_merchants_rule_only_covers_names_where_a_word_starts_with_it()
    {
        // "art" is inside Walmart, Kmart and Party City, which have nothing to do with an art shop.
        var art = Spend("Art", 500);
        Spend("ART SUPPLY CO #4", 1200);
        Spend("WALMART #55", 3000);
        Spend("KMART 0042", 2000);
        Spend("PARTY CITY", 900);

        Assert.Equal(new OpReply("Art now counts as Groceries (2 moved)"), _database.CategorizeMerchant(art.Id, "Groceries").Reply);

        Assert.Equal(["Groceries", "Groceries", "Fun", "Fun", "Fun"], new[] { "Art", "ART SUPPLY CO #4", "WALMART #55", "KMART 0042", "PARTY CITY" }.Select(title => Row(title).Category));
        // The rule goes on the same way: a later Walmart isn't taken for the art shop, and Arts and Crafts is.
        Assert.Equal("Fun", Spend("WALMART #71", 2500).Category);
        Assert.Equal("Groceries", Spend("ARTS AND CRAFTS", 700).Category);
    }

    [Theory]
    [InlineData("uber   trip", "uber", true)]
    [InlineData("sq *uber eats", "uber", true)]
    [InlineData("trader joes #12", "trader joe", true)]
    [InlineData("target00012345", "target", true)]
    [InlineData("walmart #55", "art", false)]
    [InlineData("party city", "art", false)]
    [InlineData("café roma", "café", true)]
    [InlineData("grancafé roma", "café", false)]
    [InlineData("shop 7-eleven", "7-eleven", true)]
    [InlineData("x7-eleven", "7-eleven", true)]
    [InlineData("anything", "", false)]
    public void A_rule_covers_a_name_from_the_start_of_a_word(string lowerTitle, string rule, bool covers) =>
        Assert.Equal(covers, MerchantName.RuleCovers(lowerTitle, rule));

    [Fact]
    public void Changing_to_a_missing_category_changes_nothing()
    {
        var target = Spend("TARGET #12", 2500);

        var reply = _database.CategorizePurchase(target.Id, "Nope");

        Assert.Equal("Fun", Row(target.Title).Category);
        Assert.Contains("no Nope", reply.Text);
    }

    [Fact]
    public void Marking_one_off_touches_only_the_purchase_picked()
    {
        var older = Spend("Quickride trip", 1500, daysAgo: 5);
        _ = Spend("Quickride trip two", 1800, daysAgo: 1);

        _database.MarkPurchaseOneOff(older.Id);
        Assert.True(Row("Quickride trip").OneOff);
        Assert.False(Row("Quickride trip two").OneOff);

        _database.MarkPurchaseOneOff(older.Id, false);
        Assert.False(Row("Quickride trip").OneOff);
    }

    [Fact]
    public void A_repayment_lands_on_the_picked_purchase_and_never_past_its_cost()
    {
        var older = Spend("Quickride trip", 1500, daysAgo: 5);
        _ = Spend("Quickride trip two", 1800, daysAgo: 1);

        _database.RecordRepayment(older.Id, 1000);
        _database.RecordRepayment(older.Id, 1000);

        Assert.Equal(1500, Row("Quickride trip").ReimbursedCents);
        Assert.Equal(0, Row("Quickride trip two").ReimbursedCents);
        Assert.True(_database.RecordRepayment(older.Id, null).IsAnswer);
    }

    [Fact]
    public void A_repayment_recorded_on_the_wrong_purchase_can_be_undone_and_taken_back()
    {
        var lunch = Spend("Blue Plate lunch", 2400);
        _database.RecordRepayment(lunch.Id, 1000);

        // Undo puts back what was recorded before the change, not nothing.
        var before = _database.GetRecordedRepayment(lunch.Id);
        _database.RecordRepayment(lunch.Id, 1400);
        Assert.Equal(2400, Row(lunch.Title).ReimbursedCents);
        Assert.Equal(new OpReply("$10.00 is marked repaid on Blue Plate lunch"), _database.SetRecordedRepayment(lunch.Id, before!.Value));
        Assert.Equal(1000, Row(lunch.Title).ReimbursedCents);

        // Take back repayment clears it, so the purchase counts in full again, and its Undo puts it back.
        Assert.Equal(new OpReply("Took back $10.00 repaid on Blue Plate lunch"), _database.TakeBackRepayment(lunch.Id));
        Assert.Equal((0L, 2400L), (Row(lunch.Title).ReimbursedCents, Row(lunch.Title).NetCents));
        _database.SetRecordedRepayment(lunch.Id, 1000);
        Assert.Equal(1000, Row(lunch.Title).ReimbursedCents);

        Assert.Equal(new OpReply("Nothing is marked repaid on Blue Plate lunch now"), _database.SetRecordedRepayment(lunch.Id, 0));
        Assert.Equal(new OpReply(RepaymentWords.NothingRecorded), _database.TakeBackRepayment(lunch.Id));
        _database.SetRecordedRepayment(lunch.Id, 99999);
        Assert.Equal(2400, Row(lunch.Title).ReimbursedCents);
        Assert.Equal(new OpReply("Couldn't find that purchase"), _database.TakeBackRepayment(987654));
        Assert.Null(_database.GetRecordedRepayment(987654));
    }

    [Fact]
    public void Typed_repayments_and_one_offs_still_find_the_newest_charge()
    {
        _ = Spend("Quickride trip", 1500, daysAgo: 5);
        _ = Spend("Quickride trip two", 1800, daysAgo: 1);

        _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.Reimburse, "quickride", 500, null), _today);
        _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.MarkOneOff, "quickride", null, null), _today);

        Assert.Equal(500, Row("Quickride trip two").ReimbursedCents);
        Assert.True(Row("Quickride trip two").OneOff);
        Assert.False(Row("Quickride trip").OneOff);
    }

    [Fact]
    public void A_hand_added_expense_no_rule_places_waits_under_Uncategorized_instead_of_Buffer()
    {
        _database.SaveMerchantRule("target", "Groceries");

        _database.AddExpense("Made Up Corner Shop", 900, null, _today, DateTime.Now);
        _database.AddExpense("Made Up Kiosk", 700, "No Such Category", _today, DateTime.Now);
        _database.AddExpense("Target", 2000, null, _today, DateTime.Now);

        Assert.Equal(BudgetMath.UncategorizedLabel, Row("Made Up Corner Shop").Category);
        Assert.Equal(BudgetMath.UncategorizedLabel, Row("Made Up Kiosk").Category);
        Assert.Equal("Groceries", Row("Target").Category);
    }

    [Fact]
    public void A_hand_added_expense_keeps_the_category_picked_over_a_rule()
    {
        _database.SaveMerchantRule("target", "Groceries");

        var reply = _database.AddExpense("Target", 2000, "Fun", _today, DateTime.Now);

        Assert.False(reply.IsAnswer);
        var row = Row("Target");
        Assert.Equal("Fun", row.Category);
        Assert.Equal(2000, row.AmountCents);
        Assert.True(_database.AddExpense("Target", null, "Fun", _today, DateTime.Now).IsAnswer);
        Assert.True(_database.AddExpense(" ", 100, "Fun", _today, DateTime.Now).IsAnswer);
    }

    [Fact]
    public void A_new_category_is_added_once()
    {
        Assert.False(_database.AddCategory("Pets", 4000, BudgetPeriod.Week).IsAnswer);
        Assert.True(_database.AddCategory("pets", null, BudgetPeriod.Month).IsAnswer);

        var pets = _database.GetCategories().Single(category => category.Name == "Pets");
        Assert.Equal(4000, pets.MonthlyCents);
        Assert.Equal(BudgetPeriod.Week, pets.Period);
    }

    [Fact]
    public void A_waiting_purchase_comes_off_the_list_by_its_id()
    {
        _database.AddWaitItem("headphones", 8000, DateTime.Now);
        _database.AddWaitItem("headphones case", 2000, DateTime.Now);
        var caseItem = _database.GetWaitList().Single(item => item.Description == "headphones case");

        _database.ResolveWaitItem(caseItem.Id, "skipped");

        Assert.Equal("headphones", _database.GetWaitList().Single().Description);
        Assert.Contains("already", _database.ResolveWaitItem(caseItem.Id, "bought").Text);
    }

    [Fact]
    public void A_waiting_repayment_offers_purchases_and_matches_the_one_picked()
    {
        var tacos = Spend("Tacos Place", 4000, "Meals out", daysAgo: 2);
        var pizza = Spend("Pizza Spot", 3000, "Meals out", daysAgo: 3);
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("app|m1", "Sam Lee", 1500, null, _today)));

        var repayment = _database.GetWaitingRepayments().Single();
        var candidates = _database.GetRepaymentCandidates(repayment);
        Assert.Contains(candidates, candidate => candidate.ItemId == tacos.Id);
        Assert.Contains(candidates, candidate => candidate.ItemId == pizza.Id);

        _database.MatchRepaymentTo("app|m1", pizza.Id);

        Assert.Equal(1500, Row("Pizza Spot").ReimbursedCents);
        Assert.Equal(0, Row("Tacos Place").ReimbursedCents);
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Contains("already", _database.MatchRepaymentTo("app|m1", tacos.Id).Text);
    }

    [Fact]
    public void A_waiting_repayment_can_be_cleared_by_id()
    {
        Spend("Tacos Place", 4000, "Meals out", daysAgo: 2);
        Spend("Pizza Spot", 3000, "Meals out", daysAgo: 3);
        _database.AddPaymentAppMoney(new PaymentAppRepayment("app|m1", "Sam Lee", 1500, null, _today));
        _database.AddPaymentAppMoney(new PaymentAppRepayment("app|m2", "Alex Kim", 1000, null, _today));

        _database.ClearRepaymentById("app|m2");

        Assert.Equal("app|m1", _database.GetWaitingRepayments().Single().MessageId);
    }

    [Fact]
    public void History_views_split_by_what_happened_and_reopened_shows_the_undo()
    {
        Store("paper");
        Store("laundry");
        Store("essay");
        var paper = _database.GetOpenItems().Single(item => item.Title == "paper");
        var laundry = _database.GetOpenItems().Single(item => item.Title == "laundry");
        var essay = _database.GetOpenItems().Single(item => item.Title == "essay");

        _database.SetDone(paper, true);
        _database.SetDone(essay, true);
        _database.ChangeItem(new ItemChange(ItemSource.Capture, laundry.Id, ChangeAction.Cancel), DateTime.Now);
        Assert.True(_database.ReopenEntry(_database.GetHistory().Single(entry => entry.Title == "essay")));

        Assert.Equal(["laundry", "paper"], _database.SearchHistory(null, 100, HistoryFilter.All).Select(entry => entry.Title).Order());
        Assert.Equal("paper", _database.SearchHistory(null, 100, HistoryFilter.Completed).Single().Title);
        Assert.Equal("laundry", _database.SearchHistory(null, 100, HistoryFilter.Canceled).Single().Title);
        Assert.Empty(_database.SearchHistory(null, 100, HistoryFilter.Past));

        var reopened = _database.SearchHistory(null, 100, HistoryFilter.Reopened).Single();
        Assert.Equal("essay", reopened.Title);
        Assert.Equal(HistoryAction.Reopened, reopened.Action);
        Assert.Equal("Reopened", reopened.Label);
        Assert.False(_database.CanReopen(reopened));

        Assert.Empty(_database.SearchHistory("paper", 100, HistoryFilter.Reopened));
        Assert.Single(_database.SearchHistory("ess", 100, HistoryFilter.Reopened));
    }

    private void Store(string title) => _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Task, title, null, null)]);
}
