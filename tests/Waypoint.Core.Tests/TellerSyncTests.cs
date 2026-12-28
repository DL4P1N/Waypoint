using System.Net;
using System.Text;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// Bank sync from setup to the budget, against a made-up Teller: what lands where, that it's idempotent, that a
/// purchase also read from email or a CSV counts once, pending and posted, and the problems it says plainly.
/// </summary>
public sealed class TellerSyncTests : IDisposable
{
    private const string Bank = "Fabrikam Credit Union";
    private const string Card = "Fabrikam Card";
    private const string Token = "token_madeup_fabrikam";
    // 9:30 on this PC's own clock, whatever its time zone: bank sync takes the day from the local time, so a moment
    // pinned to one zone is already tomorrow on a PC far enough east, and the install's test run would fail there.
    private static readonly DateTimeOffset Now = new(new DateTime(2026, 11, 20, 9, 30, 0));
    private static readonly DateOnly Today = new(2026, 11, 20);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly FakeTeller _teller = new();
    private readonly MemoryTokens _secrets = new();
    private readonly TellerSync _sync;
    private readonly List<object> _cardTransactions = [];
    private readonly List<object> _checkingTransactions = [];

    public TellerSyncTests()
    {
        _database = new WaypointDatabase(_path);
        _database.SaveBudgetAccount(new BudgetAccount(Card, AccountKind.Card, 10000, Today.AddDays(-30), 250000, 9, 3));
        _sync = new TellerSync(_database, _secrets, () => _teller, () => Now);
        _teller.Json("/accounts", new[]
        {
            FakeTeller.Account("acc_card", "enr_1", Bank, "Rewards Visa", "credit", "credit_card", "9876"),
            FakeTeller.Account("acc_chk", "enr_1", Bank, "Everyday Checking", "depository", "checking", "4321"),
            FakeTeller.Account("acc_sav", "enr_1", Bank, "Rainy Day Savings", "depository", "savings", "5555"),
        });
        _teller.Routes["/accounts/acc_card/transactions"] = _ => FakeTeller.Answer(HttpStatusCode.OK, System.Text.Json.JsonSerializer.Serialize(_cardTransactions));
        _teller.Routes["/accounts/acc_chk/transactions"] = _ => FakeTeller.Answer(HttpStatusCode.OK, System.Text.Json.JsonSerializer.Serialize(_checkingTransactions));
        _teller.Json("/accounts/acc_card/balances", FakeTeller.Balance("acc_card", "432.10", "1567.90"));
        _teller.Json("/accounts/acc_chk/balances", FakeTeller.Balance("acc_chk", "900.00", "875.25"));
        _teller.Json("/accounts/acc_sav/balances", FakeTeller.Balance("acc_sav", "3000.00", "3000.00"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private void SetUp()
    {
        Assert.Equal("Saved.", _sync.SaveApplicationId("app_madeup42"));
        using var zip = TestCertificate.Zip();
        Assert.StartsWith("Saved.", _sync.UseZip(zip));
    }

    private Task<string> Link() => _sync.FinishLinkAsync(new TellerEnrollment(Token, "enr_1", Bank));

    private List<SpendingRow> Spending() => _database.GetSpending(Today.AddDays(-40), Today.AddDays(5)).ToList();

    private void Card_(string id, string date, string amount, string description, string status = "posted", string type = "card_payment", string? category = null) =>
        _cardTransactions.Add(FakeTeller.Transaction(id, "acc_card", date, amount, description, status, type, category));

    [Fact]
    public async Task Linking_a_bank_syncs_its_cards_checking_and_savings_into_the_budget()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO", category: "dining");
        Card_("txn_2", "2026-11-19", "-61.07", "SUNFIELD MARKET #4", "pending", category: "groceries");
        Card_("txn_3", "2026-11-15", "200.00", "PAYMENT THANK YOU", type: "payment");
        Card_("txn_4", "2026-11-16", "15.00", "BRIGHTWATER BISTRO REFUND", type: "card_payment");
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c1", "acc_chk", "2026-11-17", "-8.25", "LANTERN BOOKS", type: "card_payment"));
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c2", "acc_chk", "2026-11-14", "1200.00", "MADE UP EMPLOYER PAYROLL", type: "ach"));

        var reply = await Link();

        Assert.StartsWith($"Linked {Bank}. Synced. 4 new purchases.", reply);
        var spending = Spending();
        Assert.Equal(2350 + 6107 - 1500 + 825, spending.Sum(row => row.AmountCents));
        Assert.Contains(spending, row => row.Title == "LANTERN BOOKS");

        var accounts = _database.GetBudgetAccounts();
        var card = accounts.Single(account => account.Name == Card);
        Assert.Equal((43210L, Today, 250000L), (card.BalanceCents, card.UpdatedOn, card.LimitCents!.Value));
        Assert.Equal(87525, accounts.Single(account => account.Kind == AccountKind.Checking).BalanceCents);
        Assert.Equal(300000, accounts.Single(account => account.Kind == AccountKind.Savings).BalanceCents);

        var link = Assert.Single(_sync.State.Links);
        Assert.Equal(1, _sync.State.LoginsUsed);
        Assert.Equal([Card, $"{Bank} Everyday Checking", $"{Bank} Rainy Day Savings"], link.Accounts.Select(account => account.BudgetName));
    }

    [Fact]
    public async Task A_transfer_out_of_checking_confirms_a_scheduled_transfer_and_says_so_once()
    {
        SetUp();
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 50000, Today.AddDays(-30)));
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [17]), Today.AddDays(-60));
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -2500, [18]), Today.AddDays(-60));
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c3", "acc_chk", "2026-11-18", "-100.00", "FABRIKAM INV TRANSFER", type: "transfer"));
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c4", "acc_chk", "2026-11-19", "-40.00", "TRANSFER TO SAVINGS", "pending", type: "transfer"));
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c5", "acc_chk", "2026-11-18", "-25.00", "ONLINE TRANSFER TO NORTHWIND SAVINGS", type: "transfer"));
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c6", "acc_chk", "2026-11-19", "15.00", "ONLINE TRANSFER FROM NORTHWIND SAVINGS", type: "transfer"));
        var told = new List<TransferStatus>();
        _sync.TransferConfirmed += told.Add;

        await Link();
        Assert.Equal("Synced. Nothing new.", await _sync.SyncAsync());

        var alert = Assert.Single(told);
        Assert.Equal(("Fabrikam transfer", "Seen in bank sync Nov 18"), (alert.Label, alert.Note));
        Assert.Equal(("$100.00 deposit", "Added to your cushion"), TransferCheck.Alert(alert));

        // A transfer isn't spending, and a pending one waits until it posts. The savings transfer is confirmed too, but
        // only money to the brokerage is added to the cushion, so only that one says so.
        Assert.Empty(Spending());
        Assert.Equal(TransferState.Confirmed, _database.GetTransferStatuses(Today).Single(status => status.Label == "Savings transfer" && status.Due == Today.AddDays(-2)).State);
        Assert.Equal(
            [("txn_c3", 10000L), ("txn_c5", 2500L), ("txn_c6", -1500L)],
            BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Rows.OrderBy(row => row.Id).Select(row => (row.Id, row.Cents)));

        // The savings account is linked, so its balance comes straight from the bank and the transfers don't move it again.
        var accounts = _database.GetCurrentAccounts(Today);
        Assert.Equal(300000, accounts.Single(account => account.Kind == AccountKind.Savings).BalanceCents);
        Assert.Equal(60000, accounts.Single(account => account.Kind == AccountKind.Cushion).BalanceCents);
    }

    private void InChecking(string id, string date, string amount, string description, string status = "posted", string type = "ach") =>
        _checkingTransactions.Add(FakeTeller.Transaction(id, "acc_chk", date, amount, description, status, type));

    [Fact]
    public async Task A_paycheck_the_bank_posts_early_is_confirmed_once_and_not_expected_again()
    {
        SetUp();
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [23], true));
        InChecking("txn_pay", "2026-11-20", "862.40", "MADE UP EMPLOYER PAYROLL");

        await Link();
        await _sync.SyncAsync();

        // The bank's balance already holds it, so the forecast doesn't add the 23rd's paycheck to it.
        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal(("Paycheck", new DateOnly(2026, 11, 23), Today, 86240L, false), (deposit.Label, deposit.DueOn, deposit.ReceivedOn, deposit.Cents, deposit.Typed));
        Assert.Empty(BudgetMath.Flows(Today, 10, _database.GetForecastSchedule(Today), [], _database.GetPayDeposits()));
        Assert.Contains("Last confirmed Nov 20, $862.40.", _database.DescribePay(Today));

        // Moving the payday doesn't count the same money as a second paycheck.
        _database.SetPaySchedule("monthly", ["22"], null, null);
        await _sync.SyncAsync();
        Assert.Single(_database.GetPayDeposits());
    }

    [Fact]
    public async Task A_paycheck_typed_as_paid_is_replaced_by_the_one_bank_sync_reads()
    {
        SetUp();
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [23], true));
        Assert.StartsWith("Got it", _database.ConfirmPayTyped(80000, Today).Text);
        InChecking("txn_pay", "2026-11-20", "862.40", "MADE UP EMPLOYER PAYROLL");

        await Link();

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((86240L, false), (deposit.Cents, deposit.Typed));
        Assert.Equal(87525, _database.GetCurrentAccounts(Today.AddDays(1)).Single(account => account.Kind == AccountKind.Checking).BalanceCents);
    }

    [Fact]
    public async Task Money_in_that_a_checking_export_wouldnt_take_for_a_paycheck_isnt_one_from_bank_sync_either()
    {
        SetUp();
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [18], true));
        InChecking("txn_far", "2026-11-18", "300.00", "MADE UP EMPLOYER PAYROLL");
        InChecking("txn_moved", "2026-11-18", "850.00", "ONLINE TRANSFER FROM OLD ACCOUNT", type: "transfer");
        InChecking("txn_invest", "2026-11-18", "850.00", "FABRIKAM INV WITHDRAWAL");
        InChecking("txn_app", "2026-11-18", "850.00", "TAILSPIN PAY CASHOUT");
        InChecking("txn_refund", "2026-11-18", "850.00", "LANTERN BOOKS", type: "card_payment");
        InChecking("txn_wait", "2026-11-18", "850.00", "MADE UP EMPLOYER PAYROLL", "pending");

        await Link();

        Assert.Empty(_database.GetPayDeposits());
        Assert.Equal(85000, Assert.Single(_database.GetWaitingRepayments()).Cents);
    }

    [Fact]
    public async Task A_paycheck_stays_expected_until_checkings_balance_is_read_with_it()
    {
        SetUp();
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [23], true));
        InChecking("txn_pay", "2026-11-20", "850.00", "MADE UP EMPLOYER PAYROLL");
        _teller.Json("/accounts/acc_chk/balances", FakeTeller.Balance("acc_chk", null, null));

        await Link();
        Assert.Empty(_database.GetPayDeposits());

        _teller.Json("/accounts/acc_chk/balances", FakeTeller.Balance("acc_chk", "900.00", "875.25"));
        await _sync.SyncAsync();
        Assert.Single(_database.GetPayDeposits());
    }

    [Fact]
    public async Task A_debit_card_refund_comes_off_spending_as_it_does_from_a_checking_export()
    {
        SetUp();
        InChecking("txn_shoes", "2026-11-15", "-80.00", "PURCHASE 11/14 ORCHARD OUTFITTERS", type: "card_payment");
        InChecking("txn_back", "2026-11-18", "80.00", "PURCHASE RETURN 11/17 ORCHARD OUTFITTERS", "pending", "card_payment");
        InChecking("txn_worded", "2026-11-18", "14.00", "PURCHASE RETURN 11/17 LANTERN BOOKS", type: "transaction");
        // None of these is a refund.
        InChecking("txn_app", "2026-11-18", "18.50", "TAILSPIN PAY PAYMENT RECEIVED", "pending");
        InChecking("txn_deposit", "2026-11-18", "25.00", "MOBILE DEPOSIT", type: "deposit");
        await Link();
        Assert.Equal([-8000L, -1400L, 8000L], Spending().Select(row => row.AmountCents).Order());

        _checkingTransactions.RemoveAt(1);
        InChecking("txn_back", "2026-11-19", "80.00", "PURCHASE RETURN 11/17 ORCHARD OUTFITTERS", type: "card_payment");
        await _sync.SyncAsync();
        Assert.Equal(-1400, Spending().Sum(row => row.AmountCents));
        Assert.Equal(87525, _database.GetCurrentAccounts(Today).Single(account => account.Kind == AccountKind.Checking).BalanceCents);
    }

    [Fact]
    public async Task Syncing_again_adds_nothing_twice()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_2", "2026-11-19", "-61.07", "SUNFIELD MARKET #4", "pending");
        Card_("txn_3", "2026-11-15", "200.00", "PAYMENT THANK YOU", type: "payment");
        await Link();

        Assert.Equal("Synced. Nothing new.", await _sync.SyncAsync());
        Assert.Equal("Synced. Nothing new.", await _sync.SyncAsync());

        Assert.Equal(2350 + 6107, Spending().Sum(row => row.AmountCents));
        Assert.Equal(43210, _database.GetCurrentAccounts(Today).Single(account => account.Name == Card).BalanceCents);
    }

    [Fact]
    public async Task A_purchase_already_read_from_an_alert_email_counts_once()
    {
        SetUp();
        _database.ImportTransactions(Card, [new(new DateOnly(2026, 11, 18), "BRIGHTWATER BISTRO", 2350, "AAMkAD-madeup-message-1")]);
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO #22 FABRIKAM ZZ");

        await Link();

        Assert.Equal(2350, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task A_purchase_from_email_csv_and_bank_sync_counts_once_whichever_comes_first()
    {
        SetUp();
        var day = new DateOnly(2026, 11, 18);
        _database.ImportTransactions(Card, [new(day, "BRIGHTWATER BISTRO #22", 2350)]);
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO #22 FABRIKAM ZZ");
        await Link();

        _database.ImportTransactions(Card, [new(day, "BRIGHTWATER BISTRO", 2350, "AAMkAD-madeup-message-1")]);

        Assert.Equal(2350, Spending().Sum(row => row.AmountCents));
        Assert.Single(Spending());
    }

    [Fact]
    public async Task A_typed_purchase_then_an_alert_then_bank_sync_counts_once_and_moves_the_card_once()
    {
        SetUp();
        var day = new DateOnly(2026, 11, 18);
        _database.CompleteCapture(_database.AddCapture("bistro 23.50"), [new SortedItem(ItemKind.Expense, "Bistro", day, 2350)]);
        _database.ImportTransactions(Card, [new(day, "BRIGHTWATER BISTRO", 2350, "AAMkAD-madeup-message-1")]);
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO #22");
        _teller.Json("/accounts/acc_card/balances", FakeTeller.Balance("acc_card", null, "1567.90"));

        await Link();

        Assert.Equal(2350, Spending().Sum(row => row.AmountCents));
        Assert.Equal(10000 + 2350, _database.GetCurrentAccounts(Today).Single(account => account.Name == Card).BalanceCents);
    }

    [Fact]
    public async Task A_bank_purchase_then_the_same_purchase_in_a_card_csv_counts_once()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO #22");
        await Link();

        Assert.Equal(0, _database.ImportTransactions(Card, [new(new DateOnly(2026, 11, 19), "BRIGHTWATER BISTRO #22 FABRIKAM", 2350)]).Added);

        Assert.Equal(2350, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task A_pending_charge_that_posts_under_the_same_id_keeps_one_row_at_the_posted_amount()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-40.00", "BRIGHTWATER BISTRO", "pending");
        await Link();

        _cardTransactions.Clear();
        Card_("txn_1", "2026-11-19", "-48.00", "BRIGHTWATER BISTRO");
        await _sync.SyncAsync();

        var row = Assert.Single(Spending());
        Assert.Equal((4800L, new DateOnly(2026, 11, 18)), (row.AmountCents, row.Date));
    }

    [Fact]
    public async Task A_tip_added_when_a_typed_purchase_posts_shows_in_spending_and_keeps_what_was_paid_back()
    {
        SetUp();
        var day = new DateOnly(2026, 11, 18);
        _database.CompleteCapture(_database.AddCapture("bistro 40"), [new SortedItem(ItemKind.Expense, "Bistro", day, 4000)]);
        var typed = Assert.Single(Spending());
        _database.RecordRepayment(typed.Id, 1000);
        Card_("txn_1", "2026-11-18", "-40.00", "BRIGHTWATER BISTRO", "pending");
        await Link();
        Assert.Equal(4000, Assert.Single(Spending()).AmountCents);

        // It posts with an $8.00 tip. The typed purchase is the one that's counted, so the tip goes on it.
        _cardTransactions.Clear();
        Card_("txn_1", "2026-11-19", "-48.00", "BRIGHTWATER BISTRO");
        await _sync.SyncAsync();

        var row = Assert.Single(Spending());
        Assert.Equal((typed.Id, 4800L, 1000L, typed.Category, "Bistro"), (row.Id, row.AmountCents, row.ReimbursedCents, row.Category, row.Title));
    }

    [Fact]
    public async Task A_tip_goes_on_an_alert_row_the_bank_row_was_matched_with()
    {
        SetUp();
        var day = new DateOnly(2026, 11, 18);
        _database.ImportTransactions(Card, [new(day, "BRIGHTWATER BISTRO", 4000, "AAMkAD-madeup-message-1")]);
        Card_("txn_1", "2026-11-18", "-40.00", "BRIGHTWATER BISTRO", "pending");
        await Link();

        _cardTransactions.Clear();
        Card_("txn_1", "2026-11-19", "-48.00", "BRIGHTWATER BISTRO");
        await _sync.SyncAsync();

        Assert.Equal(4800, Assert.Single(Spending()).AmountCents);
    }

    [Fact]
    public async Task A_pending_charge_that_posts_under_a_new_id_is_moved_over_not_added_again()
    {
        SetUp();
        Card_("txn_p", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO", "pending");
        await Link();

        _cardTransactions.Clear();
        Card_("txn_q", "2026-11-19", "-23.50", "BRIGHTWATER BISTRO");
        await _sync.SyncAsync();
        await _sync.SyncAsync();

        Assert.Equal(2350, Assert.Single(Spending()).AmountCents);
    }

    [Fact]
    public async Task A_pending_hold_the_bank_drops_comes_off_the_budget()
    {
        SetUp();
        Card_("txn_hold", "2026-11-18", "-1.00", "QUICKFUEL 0042", "pending");
        Card_("txn_1", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        await Link();

        _cardTransactions.RemoveAt(0);
        Card_("txn_fuel", "2026-11-19", "-45.33", "QUICKFUEL 0042");
        await _sync.SyncAsync();

        Assert.Equal(2350 + 4533, Spending().Sum(row => row.AmountCents));
    }

    [Theory]
    [InlineData("posted")]
    [InlineData("pending")]
    public async Task A_pending_charge_the_bank_leaves_out_of_one_sync_counts_again_when_it_comes_back(string status)
    {
        SetUp();
        _database.SaveCategory(new BudgetCategory("Meals out", 20000));
        Card_("txn_1", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        await Link();
        _database.CategorizePurchase(Spending().Single(row => row.Title == "BLUE PLATE").Id, "Meals out");

        _cardTransactions.RemoveAt(1);
        await _sync.SyncAsync();
        Assert.Equal(2350, Assert.Single(Spending()).AmountCents);

        Card_("txn_p", "2026-11-19", "-46.00", "BLUE PLATE", status);
        await _sync.SyncAsync();
        await _sync.SyncAsync();

        var back = Assert.Single(Spending(), row => row.Title == "BLUE PLATE");
        Assert.Equal((4600L, "Meals out"), (back.AmountCents, back.Category));
        Assert.Equal(2, Spending().Count);
    }

    [Fact]
    public async Task A_pending_charge_that_was_deleted_stays_deleted_when_it_comes_back()
    {
        SetUp();
        Card_("txn_1", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        await Link();
        _database.DeletePurchase(Assert.Single(Spending(), row => row.Title == "BLUE PLATE").Id, Now.LocalDateTime);

        _cardTransactions.RemoveAt(1);
        await _sync.SyncAsync();
        Card_("txn_p", "2026-11-19", "-46.00", "BLUE PLATE");
        await _sync.SyncAsync();

        Assert.Equal("BRIGHTWATER BISTRO", Assert.Single(Spending()).Title);
    }

    [Fact]
    public async Task A_pending_charge_that_was_deleted_stays_deleted_when_it_posts_under_a_new_id()
    {
        SetUp();
        Card_("txn_1", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        await Link();
        _database.DeletePurchase(Assert.Single(Spending(), row => row.Title == "BLUE PLATE").Id, Now.LocalDateTime);

        // The bank posts it the next day under an ID of its own, and the pending one is gone from its list.
        _cardTransactions.RemoveAt(1);
        Card_("txn_q", "2026-11-19", "-40.00", "BLUE PLATE");
        await _sync.SyncAsync();
        await _sync.SyncAsync();

        Assert.Equal("BRIGHTWATER BISTRO", Assert.Single(Spending()).Title);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_deleted_pending_charge_stays_deleted_when_a_later_purchase_there_posts_with_it(bool newestFirst)
    {
        SetUp();
        Card_("txn_p", "2026-11-14", "-4.50", "BLUE PLATE", "pending");
        await Link();
        _database.DeletePurchase(Assert.Single(Spending()).Id, Now.LocalDateTime);

        // Both post before the next sync, and the later one was never seen pending.
        _cardTransactions.Clear();
        Card_("txn_new", "2026-11-16", "-4.50", "BLUE PLATE");
        Card_("txn_q", "2026-11-14", "-4.50", "BLUE PLATE");
        if (!newestFirst)
        {
            _cardTransactions.Reverse();
        }

        await _sync.SyncAsync();
        await _sync.SyncAsync();

        Assert.Equal(new DateOnly(2026, 11, 16), Assert.Single(Spending()).Date);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_pending_charge_is_moved_to_the_posted_one_nearest_it_in_any_order(bool newestFirst)
    {
        SetUp();
        Card_("txn_p", "2026-11-14", "-4.50", "BLUE PLATE", "pending");
        await Link();

        _cardTransactions.Clear();
        Card_("txn_new", "2026-11-16", "-4.50", "BLUE PLATE");
        Card_("txn_q", "2026-11-14", "-4.50", "BLUE PLATE");
        if (!newestFirst)
        {
            _cardTransactions.Reverse();
        }

        await _sync.SyncAsync();

        Assert.Equal([new DateOnly(2026, 11, 14), new DateOnly(2026, 11, 16)], Spending().Select(row => row.Date).Order());
    }

    [Fact]
    public async Task A_pending_charge_that_was_deleted_stays_deleted_beside_another_of_the_same_amount()
    {
        SetUp();
        Card_("txn_a", "2026-11-14", "-4.50", "BLUE PLATE", "pending");
        Card_("txn_b", "2026-11-14", "-4.50", "LANTERN BOOKS", "pending");
        await Link();
        _database.DeletePurchase(Assert.Single(Spending(), row => row.Title == "BLUE PLATE").Id, Now.LocalDateTime);

        _cardTransactions.Clear();
        Card_("txn_c", "2026-11-14", "-4.50", "BLUE PLATE");
        Card_("txn_d", "2026-11-14", "-4.50", "LANTERN BOOKS");
        await _sync.SyncAsync();

        Assert.Equal("LANTERN BOOKS", Assert.Single(Spending()).Title);
    }

    [Fact]
    public async Task A_pending_charge_that_comes_back_after_its_card_file_was_imported_counts_once()
    {
        SetUp();
        Card_("txn_1", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        await Link();

        _cardTransactions.RemoveAt(1);
        await _sync.SyncAsync();
        _database.ImportTransactions(Card, [new(new DateOnly(2026, 11, 18), "BLUE PLATE #7", 4000)]);
        Card_("txn_p", "2026-11-19", "-40.00", "BLUE PLATE");
        await _sync.SyncAsync();

        Assert.Equal(2350 + 4000, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task Two_linked_cards_that_count_as_one_keep_each_others_pending_charges()
    {
        SetUp();
        _teller.Json("/accounts", new[]
        {
            FakeTeller.Account("acc_card", "enr_1", Bank, "Rewards Visa", "credit", "credit_card", "9876"),
            FakeTeller.Account("acc_two", "enr_1", Bank, "Travel Visa", "credit", "credit_card", "1122"),
        });
        var travel = new List<object> { FakeTeller.Transaction("txn_t0", "acc_two", "2026-11-15", "-12.00", "LANTERN BOOKS") };
        _teller.Routes["/accounts/acc_two/transactions"] = _ => FakeTeller.Answer(HttpStatusCode.OK, System.Text.Json.JsonSerializer.Serialize(travel));
        _teller.Json("/accounts/acc_two/balances", FakeTeller.Balance("acc_two", "10.00", "900.00"));
        Card_("txn_0", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        await Link();
        _sync.SetBudgetName("acc_two", Card);

        // As a setup saved before each account's pending charges were remembered: nothing is dropped until they are.
        _database.SetPreference(TellerSync.StateKey, _database.GetPreference(TellerSync.StateKey)!.Replace("\"Pending\":[]", "\"Pending\":null", StringComparison.Ordinal));
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        travel.Add(FakeTeller.Transaction("txn_t1", "acc_two", "2026-11-18", "-61.07", "SUNFIELD MARKET #4", "pending"));
        await _sync.SyncAsync();
        await _sync.SyncAsync();
        Assert.Equal(1200 + 2350 + 4000 + 6107, Spending().Sum(row => row.AmountCents));

        // One the bank really dropped still comes off.
        travel.RemoveAt(1);
        await _sync.SyncAsync();
        Assert.Equal(1200 + 2350 + 4000, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task A_linked_card_that_lists_no_transactions_doesnt_keep_its_twins_pending_charges_from_settling()
    {
        SetUp();
        _teller.Json("/accounts", new object[]
        {
            FakeTeller.Account("acc_card", "enr_1", Bank, "Rewards Visa", "credit", "credit_card", "9876"),
            // The bank gives this one a balance and no list of transactions.
            new
            {
                id = "acc_two",
                enrollment_id = "enr_1",
                institution = new { id = "fabrikam_credit_union", name = Bank },
                name = "Travel Visa",
                type = "credit",
                subtype = "credit_card",
                last_four = "1122",
                currency = "USD",
                status = "open",
                links = new { self = "https://api.teller.io/accounts/acc_two", balances = "https://api.teller.io/accounts/acc_two/balances" },
            },
        });
        _teller.Json("/accounts/acc_two/balances", FakeTeller.Balance("acc_two", "10.00", "900.00"));
        Card_("txn_0", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        await Link();
        _sync.SetBudgetName("acc_two", Card);
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        Card_("txn_h", "2026-11-18", "-75.00", "HARBOR FUEL", "pending");
        await _sync.SyncAsync();
        Assert.Equal(2350 + 4000 + 7500, Spending().Sum(row => row.AmountCents));

        // One posts under an ID of its own, and the bank drops the other.
        _cardTransactions.RemoveRange(1, 2);
        Card_("txn_q", "2026-11-19", "-40.00", "BLUE PLATE");
        await _sync.SyncAsync();
        await _sync.SyncAsync();

        Assert.Equal(["BLUE PLATE", "BRIGHTWATER BISTRO"], Spending().Select(row => row.Title).Order());
        Assert.Equal(2350 + 4000, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task While_a_twin_cards_pending_charges_cant_be_read_a_posted_one_counts_once_and_none_is_dropped()
    {
        SetUp();
        _teller.Json("/accounts", new[]
        {
            FakeTeller.Account("acc_card", "enr_1", Bank, "Rewards Visa", "credit", "credit_card", "9876"),
            FakeTeller.Account("acc_two", "enr_1", Bank, "Travel Visa", "credit", "credit_card", "1122"),
        });
        _teller.Json("/accounts/acc_two/transactions", Array.Empty<object>());
        _teller.Json("/accounts/acc_two/balances", FakeTeller.Balance("acc_two", "10.00", "900.00"));
        Card_("txn_0", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        Card_("txn_h", "2026-11-18", "-75.00", "HARBOR FUEL", "pending");
        await Link();
        _sync.SetBudgetName("acc_two", Card);

        // A setup saved before pending charges were remembered, for either card, and from here on the bank won't list the
        // other card's.
        _database.SetPreference(TellerSync.StateKey, System.Text.RegularExpressions.Regex.Replace(_database.GetPreference(TellerSync.StateKey)!, "\"Pending\":\\[[^]]*\\]", "\"Pending\":null"));
        Assert.All(_sync.State.Links.Single().Accounts, account => Assert.Null(account.Pending));
        _teller.Json("/accounts/acc_two/transactions", new { error = new { code = "made_up_problem", message = "Made up problem." } }, HttpStatusCode.InternalServerError);
        _cardTransactions.RemoveRange(1, 2);
        Card_("txn_q", "2026-11-19", "-40.00", "BLUE PLATE");
        await _sync.SyncAsync();
        await _sync.SyncAsync();

        // The hold may be the other card's, still pending there, so it stays. The one that posted counts once.
        Assert.Equal(["BLUE PLATE", "BRIGHTWATER BISTRO", "HARBOR FUEL"], Spending().Select(row => row.Title).Order());
        Assert.Equal(2350 + 4000 + 7500, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task A_twin_card_that_can_never_be_read_doesnt_keep_a_dropped_charge_this_card_listed_itself()
    {
        SetUp();
        _teller.Json("/accounts", new[]
        {
            FakeTeller.Account("acc_card", "enr_1", Bank, "Rewards Visa", "credit", "credit_card", "9876"),
            FakeTeller.Account("acc_two", "enr_1", Bank, "Travel Visa", "credit", "credit_card", "1122"),
        });
        var travel = new List<object> { FakeTeller.Transaction("txn_t0", "acc_two", "2026-11-15", "-12.00", "LANTERN BOOKS") };
        _teller.Routes["/accounts/acc_two/transactions"] = _ => FakeTeller.Answer(HttpStatusCode.OK, System.Text.Json.JsonSerializer.Serialize(travel));
        _teller.Json("/accounts/acc_two/balances", FakeTeller.Balance("acc_two", "10.00", "900.00"));
        Card_("txn_0", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        Card_("txn_h", "2026-11-18", "-75.00", "HARBOR FUEL", "pending");
        await Link();
        _sync.SetBudgetName("acc_two", Card);
        travel.Add(FakeTeller.Transaction("txn_t1", "acc_two", "2026-11-18", "-61.07", "SUNFIELD MARKET #4", "pending"));
        await _sync.SyncAsync();

        // What the other card has pending isn't known, and it can't be read again. The bank drops this card's hold.
        _database.SetPreference(TellerSync.StateKey, _database.GetPreference(TellerSync.StateKey)!.Replace("\"Pending\":[\"txn_t1\"]", "\"Pending\":null", StringComparison.Ordinal));
        _teller.Json("/accounts/acc_two/transactions", new { error = new { code = "made_up_problem", message = "Made up problem." } }, HttpStatusCode.InternalServerError);
        _cardTransactions.RemoveAt(1);
        Card_("txn_n", "2026-11-19", "-30.00", "BLUE PLATE", "pending");
        await _sync.SyncAsync();
        Assert.Equal(["BLUE PLATE", "BRIGHTWATER BISTRO", "LANTERN BOOKS", "SUNFIELD MARKET #4"], Spending().Select(row => row.Title).Order());

        // One first seen while the other card couldn't be read is known to be this card's too. The other's own stays.
        _cardTransactions.RemoveAt(1);
        await _sync.SyncAsync();
        Assert.Equal(["BRIGHTWATER BISTRO", "LANTERN BOOKS", "SUNFIELD MARKET #4"], Spending().Select(row => row.Title).Order());
    }

    [Fact]
    public async Task An_empty_answer_drops_no_pending_charges()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO", "pending");
        await Link();

        _cardTransactions.Clear();
        await _sync.SyncAsync();

        Assert.Equal(2350, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task A_card_payment_seen_from_both_checking_and_the_card_lowers_the_card_once()
    {
        using var profiles = BankProfiles.Use(BankProfiles.Parse("""{ "card": { "name": "Fabrikam Card", "paymentDescriptors": ["FABRIKAM CARD PMT"] } }"""));
        SetUp();
        Card_("txn_pay", "2026-11-15", "200.00", "PAYMENT THANK YOU", type: "payment");
        _checkingTransactions.Add(FakeTeller.Transaction("txn_cp", "acc_chk", "2026-11-14", "-200.00", "FABRIKAM CARD PMT 1234", type: "ach"));
        _teller.Json("/accounts/acc_card/balances", FakeTeller.Balance("acc_card", null, "1567.90"));

        await Link();

        Assert.Equal(10000 - 20000, _database.GetCurrentAccounts(Today).Single(account => account.Name == Card).BalanceCents);
        Assert.Empty(Spending());
    }

    [Fact]
    public async Task A_bill_due_today_counts_until_the_bank_shows_it_waiting_or_posted()
    {
        SetUp();
        _database.AddScheduledItem(new ScheduledItem("Internet", -5500, [20]), Today.AddDays(-60));
        IReadOnlySet<DateOnly>? Owed() => _database.GetForecastSchedule(Today).Single(item => item.Label == "Internet").Owed;

        // The bank's balance is from today and shows nothing of it, so it's still to come out.
        await Link();
        Assert.Equal([Today], Owed());
        Assert.Null(BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Pending);

        // Waiting to leave, it's already off what the bank says can be spent, so it isn't taken off again.
        InChecking("txn_net", "2026-11-20", "-55.00", "BROOKLINE FIBER AUTOPAY", "pending");
        await _sync.SyncAsync();
        Assert.Null(Owed());
        Assert.Equal([new BankPendingRow(Today, 5500)], BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Pending);
        Assert.Equal(87525, _database.GetCurrentAccounts(Today).Single(account => account.Kind == AccountKind.Checking).BalanceCents);

        // Posted, it's among the rows bank sync keeps, and nothing is left waiting.
        _checkingTransactions.Clear();
        InChecking("txn_net", "2026-11-20", "-55.00", "BROOKLINE FIBER AUTOPAY");
        await _sync.SyncAsync();
        Assert.Null(Owed());
        Assert.Null(BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Pending);

        // A hold the bank dropped was never paid.
        _checkingTransactions.Clear();
        _database.SetPreference(BankTransfers.PreferenceKey, new BankTransfers(Today, [], [new BankPendingRow(Today, 5500)]).ToJson());
        await _sync.SyncAsync();
        Assert.Equal([Today], Owed());
    }

    [Fact]
    public async Task A_cards_autopay_due_today_counts_until_the_bank_shows_its_payment_waiting()
    {
        using var profiles = BankProfiles.Use(BankProfiles.Parse("""{ "card": { "name": "Fabrikam Card", "paymentDescriptors": ["FABRIKAM CARD PMT"] } }"""));
        _database.SaveBudgetAccount(new BudgetAccount(Card, AccountKind.Card, 10000, Today.AddDays(-30), 250000, 9, 20));
        SetUp();
        DateOnly? Owed() => _database.GetCurrentAccounts(Today).Single(account => account.Name == Card).AutopayOwedOn;

        await Link();
        Assert.Equal(Today, Owed());

        InChecking("txn_cp", "2026-11-20", "-432.10", "FABRIKAM CARD PMT 1234", "pending");
        await _sync.SyncAsync();
        Assert.Null(Owed());
        Assert.Equal([new BankPendingRow(Today, 43210, Card)], BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Pending);

        // A payment to the card says nothing about a bill of the same amount.
        _database.AddScheduledItem(new ScheduledItem("Car loan", -43210, [20]), Today.AddDays(-60));
        Assert.Equal([Today], _database.GetForecastSchedule(Today).Single(item => item.Label == "Car loan").Owed);
    }

    [Fact]
    public void What_was_waiting_to_leave_checking_is_kept_with_the_bank_rows_and_left_out_when_theres_none()
    {
        var kept = new BankTransfers(Today, [new BankTransferRow("txn_1", Today, 2500, "TRANSFER TO SAVINGS")], [new BankPendingRow(Today, 5500), new BankPendingRow(Today.AddDays(-1), 43210, Card)]);

        Assert.Equal("""{"through":"2026-11-20","rows":[{"id":"txn_1","on":"2026-11-20","cents":2500,"description":"TRANSFER TO SAVINGS","told":false}],"pending":[{"on":"2026-11-19","cents":43210,"card":"Fabrikam Card"},{"on":"2026-11-20","cents":5500}]}""", kept.ToJson());
        Assert.Equal([new BankPendingRow(Today.AddDays(-1), 43210, Card), new BankPendingRow(Today, 5500)], BankTransfers.Parse(kept.ToJson()).Pending);
        Assert.DoesNotContain("pending", (kept with { Pending = [] }).ToJson());

        // A sync replaces what was waiting, and anything else that adds rows keeps it.
        Assert.Equal(kept.Pending, kept.With([], Today).Pending);
        Assert.Empty(kept.With([], Today, pending: []).Pending!);
    }

    [Fact]
    public async Task With_bank_profiles_that_cant_be_read_it_waits_and_catches_up_once_theyre_fixed()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO", category: "dining");
        using (BankProfiles.Use(new BankProfiles { Problem = "Made up problem." }))
        {
            await Link();

            Assert.Empty(Spending());
            Assert.Equal(BankProfiles.Waits, _sync.LastProblem);
        }

        await _sync.SyncAsync();

        Assert.Single(Spending());
        Assert.Null(_sync.LastProblem);
    }

    [Fact]
    public async Task Bank_categories_find_the_budget_categories_that_go_by_them()
    {
        _database.SaveCategory(new BudgetCategory("Groceries", 40000));
        _database.SaveCategory(new BudgetCategory("Meals out", 15000));
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO", category: "dining");
        Card_("txn_2", "2026-11-18", "-61.07", "SUNFIELD MARKET #4", category: "groceries");

        await Link();

        var spending = Spending();
        Assert.Equal("Meals out", spending.Single(row => row.Title == "BRIGHTWATER BISTRO").Category);
        Assert.Equal("Groceries", spending.Single(row => row.Title == "SUNFIELD MARKET #4").Category);
    }

    [Fact]
    public async Task A_bank_that_wants_a_security_code_asks_for_link_again_and_the_rest_carries_on()
    {
        SetUp();
        await Link();
        _teller.Error("/accounts", HttpStatusCode.NotFound, "enrollment.disconnected.user_action.mfa_required", "User MFA is required.");

        var reply = await _sync.SyncAsync();

        Assert.Contains("security code", reply);
        Assert.Equal(TellerProblemKind.LinkAgain, Assert.Single(_sync.State.Links).Problem);
        Assert.Contains("Link again", _sync.Describe());
        Assert.Null(_sync.BeginLink("enr_1").Problem);

        _teller.Json("/accounts", Array.Empty<object>());
        var again = await _sync.FinishLinkAsync(new TellerEnrollment(Token, "enr_1", Bank));
        Assert.StartsWith($"{Bank} is linked again.", again);
        Assert.Null(Assert.Single(_sync.State.Links).Problem);
        Assert.Equal(1, _sync.State.LoginsUsed);
    }

    [Fact]
    public async Task Being_offline_is_said_plainly_and_nothing_is_marked_on_the_bank()
    {
        SetUp();
        await Link();
        _teller.Throw = new HttpRequestException("No such host is known.");

        Assert.Equal(TellerProblems.Offline, await _sync.SyncAsync());
        Assert.Equal(TellerProblems.Offline, _sync.Describe());
        Assert.Null(Assert.Single(_sync.State.Links).Problem);

        _teller.Throw = null;
        Assert.StartsWith("Synced.", await _sync.SyncAsync());
        Assert.StartsWith("Linked to 1 bank.", _sync.Describe());
    }

    [Fact]
    public async Task A_certificate_teller_turns_down_asks_for_a_new_teller_zip()
    {
        SetUp();
        await Link();
        _teller.Error("/accounts", HttpStatusCode.BadRequest, "bad_request", "Missing certificate: Retry request using your Teller client certificate.");

        Assert.Equal(TellerProblems.CertificateTurnedDown, await _sync.SyncAsync());
        Assert.True(_sync.State.CertificateTurnedDown);

        using var zip = TestCertificate.Zip();
        _sync.UseZip(zip);
        Assert.False(_sync.State.CertificateTurnedDown);
    }

    [Fact]
    public void After_100_bank_logins_a_new_bank_is_turned_away_but_link_again_still_works()
    {
        SetUp();
        _database.SetPreference(TellerSync.StateKey, _database.GetPreference(TellerSync.StateKey)!.Replace("\"LoginsUsed\":0", "\"LoginsUsed\":100"));

        Assert.Equal(TellerProblems.LoginLimitReached, _sync.BeginLink().Problem);
        Assert.Null(_sync.BeginLink("enr_1").Problem);
    }

    [Fact]
    public void Linking_waits_for_each_step_in_turn()
    {
        Assert.Equal("Save your application ID first.", _sync.BeginLink().Problem);
        _sync.SaveApplicationId("app_madeup42");
        Assert.Equal("Pick your teller.zip first.", _sync.BeginLink().Problem);
        using var zip = TestCertificate.Zip();
        _sync.UseZip(zip);

        Assert.Equal(new TellerLinkStart("app_madeup42", null, null), _sync.BeginLink());
    }

    [Theory]
    [InlineData("")]
    [InlineData("not an id")]
    [InlineData("app_<script>")]
    public void Only_a_real_looking_application_id_is_saved(string id)
    {
        Assert.NotEqual("Saved.", _sync.SaveApplicationId(id));
        Assert.Null(_sync.State.ApplicationId);
    }

    [Fact]
    public async Task Secrets_never_land_in_the_database_or_its_preferences()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO");
        await Link();

        var state = _database.GetPreference(TellerSync.StateKey)!;
        Assert.DoesNotContain(Token, state);
        Assert.DoesNotContain("PRIVATE KEY", state);
        Assert.DoesNotContain("CERTIFICATE", state);

        SqliteConnection.ClearAllPools();
        var bytes = Encoding.UTF8.GetString(File.ReadAllBytes(_path)) + (File.Exists(_path + "-wal") ? Encoding.UTF8.GetString(File.ReadAllBytes(_path + "-wal")) : "");
        Assert.DoesNotContain(Token, bytes);
        Assert.DoesNotContain("PRIVATE KEY", bytes);

        Assert.Contains(Token, _secrets.Value);
        Assert.Contains("PRIVATE KEY", _secrets.Value);
    }

    [Fact]
    public async Task Removing_a_bank_tells_teller_forgets_its_token_and_keeps_what_it_added()
    {
        SetUp();
        Card_("txn_1", "2026-11-18", "-23.50", "BRIGHTWATER BISTRO");
        await Link();
        foreach (var account in new[] { "acc_card", "acc_chk", "acc_sav" })
        {
            _teller.Routes[$"DELETE /accounts/{account}"] = _ => new HttpResponseMessage(HttpStatusCode.NoContent);
        }

        var reply = await _sync.RemoveLinkAsync("enr_1");

        Assert.StartsWith($"Removed {Bank}.", reply);
        Assert.Equal(3, _teller.Requests.Count(request => request.Method == HttpMethod.Delete));
        Assert.Empty(_sync.State.Links);
        Assert.DoesNotContain(Token, _secrets.Value);
        Assert.Equal(2350, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task Removing_a_bank_while_offline_still_takes_it_off_here()
    {
        SetUp();
        await Link();
        _teller.Throw = new HttpRequestException("No such host is known.");

        Assert.Contains("Teller dashboard", await _sync.RemoveLinkAsync("enr_1"));
        Assert.Empty(_sync.State.Links);
    }

    [Fact]
    public async Task An_account_can_be_set_to_count_as_another_budget_account()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Lucerne Checking", AccountKind.Checking, 0, Today.AddDays(-5)));
        SetUp();
        await Link();

        Assert.Contains("Lucerne Checking", _sync.BudgetNamesFor(AccountKind.Checking));
        Assert.StartsWith("Saved.", _sync.SetBudgetName("acc_chk", "Lucerne Checking"));
        _checkingTransactions.Add(FakeTeller.Transaction("txn_c1", "acc_chk", "2026-11-19", "-8.25", "LANTERN BOOKS", type: "card_payment"));
        await _sync.SyncAsync();

        Assert.Equal(87525, _database.GetBudgetAccounts().Single(account => account.Name == "Lucerne Checking").BalanceCents);
        Assert.Equal(825, Spending().Single(row => row.Title == "LANTERN BOOKS").AmountCents);
    }

    [Fact]
    public async Task After_Change_a_pending_charge_the_bank_drops_still_comes_off()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 0, Today.AddDays(-5)));
        SetUp();
        Card_("txn_hold", "2026-11-18", "-75.00", "HARBOR FUEL", "pending");
        Card_("txn_1", "2026-11-17", "-23.50", "BRIGHTWATER BISTRO");
        await Link();
        _sync.SetBudgetName("acc_card", "Contoso Card");

        _cardTransactions.RemoveAt(0);
        await _sync.SyncAsync();

        Assert.Equal("BRIGHTWATER BISTRO", Assert.Single(Spending()).Title);
    }

    [Fact]
    public async Task After_Change_a_pending_charge_that_posts_under_a_new_id_counts_once()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 0, Today.AddDays(-5)));
        SetUp();
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        Card_("txn_q", "2026-11-18", "-6.25", "LANTERN BOOKS", "pending");
        await Link();
        _database.DeletePurchase(Assert.Single(Spending(), row => row.Title == "LANTERN BOOKS").Id, Now.LocalDateTime);
        _sync.SetBudgetName("acc_card", "Contoso Card");

        _cardTransactions.Clear();
        Card_("txn_p2", "2026-11-19", "-40.00", "BLUE PLATE");
        Card_("txn_q2", "2026-11-19", "-6.25", "LANTERN BOOKS");
        await _sync.SyncAsync();

        Assert.Equal(4000, Assert.Single(Spending()).AmountCents);
    }

    [Fact]
    public async Task After_Change_another_card_on_the_old_name_leaves_its_pending_charges()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 0, Today.AddDays(-5)));
        SetUp();

        // The card that keeps the name is read after the one that leaves it.
        _teller.Json("/accounts", new[]
        {
            FakeTeller.Account("acc_card", "enr_1", Bank, "Rewards Visa", "credit", "credit_card", "9876"),
            FakeTeller.Account("acc_two", "enr_1", Bank, "Travel Visa", "credit", "credit_card", "1122"),
        });
        _teller.Json("/accounts/acc_two/transactions", new[] { FakeTeller.Transaction("txn_t0", "acc_two", "2026-11-15", "-12.00", "LANTERN BOOKS") });
        _teller.Json("/accounts/acc_two/balances", FakeTeller.Balance("acc_two", "10.00", "900.00"));
        await Link();
        _sync.SetBudgetName("acc_two", Card);
        Card_("txn_p", "2026-11-18", "-40.00", "BLUE PLATE", "pending");
        await _sync.SyncAsync();
        _sync.SetBudgetName("acc_card", "Contoso Card");

        await _sync.SyncAsync();

        Assert.Equal(1200 + 4000, Spending().Sum(row => row.AmountCents));
    }

    [Fact]
    public async Task After_Change_the_account_sync_made_can_be_removed_and_the_one_the_bank_counts_as_cant()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 0, Today.AddDays(-5)));
        SetUp();
        await Link();
        var made = _sync.State.Links.Single().Accounts.Single(account => account.Id == "acc_card").BudgetName;
        Assert.Contains(_database.GetBudgetAccounts(), account => account.Name == made);

        // While the bank still counts as it, removing it would only last until the next sync.
        var (refused, nothing) = _database.RemoveAccount(made, Today);
        Assert.True(refused.IsAnswer);
        Assert.Contains("linked through bank sync", refused.Text);
        Assert.Null(nothing);

        Assert.StartsWith("Saved.", _sync.SetBudgetName("acc_card", "Contoso Card"));
        await _sync.SyncAsync();
        Assert.Equal($"Removed {made}. Its purchases stay.", _database.RemoveAccount(made, Today).Reply.Text);

        // It stays gone after another sync, and the card the bank counts as now can't be removed.
        await _sync.SyncAsync();
        Assert.DoesNotContain(_database.GetBudgetAccounts(), account => account.Name == made);
        Assert.Contains("linked through bank sync", _database.RemoveAccount("Contoso Card", Today).Reply.Text);
        Assert.Contains(_database.GetBudgetAccounts(), account => account.Name == "Contoso Card");
    }

    private string? LinkedNamesSent() =>
        _database.ReadSyncFeed("2f7ae4ac000000000000000000000000", new SyncCursor("none", 0), 10_000, int.MaxValue).Records
            .Where(record => record.Table == "preferences" && record.Uid == "pref:bank_linked_accounts")
            .Select(record => SyncJson.ToJson(record).ToJsonString())
            .SingleOrDefault();

    [Fact]
    public async Task The_phones_are_sent_the_names_a_linked_bank_counts_as_and_nothing_else_about_it()
    {
        _database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        SetUp();
        Assert.Null(_database.GetPreference("bank_linked_accounts"));
        Assert.Null(LinkedNamesSent());

        await Link();
        Assert.Equal($"[\"{Card}\",\"{Bank} Everyday Checking\",\"{Bank} Rainy Day Savings\"]", _database.GetPreference("bank_linked_accounts"));
        var sent = LinkedNamesSent()!;
        Assert.Contains(Card, sent, StringComparison.Ordinal);
        foreach (var kept in new[] { "acc_", "enr_", Token, "app_", "9876", "Rewards Visa" })
        {
            Assert.DoesNotContain(kept, sent, StringComparison.Ordinal);
        }

        // It follows Change at once, and says none are linked once the bank is taken off.
        _sync.SetBudgetName("acc_card", "Contoso Card");
        Assert.StartsWith("[\"Contoso Card\",", _database.GetPreference("bank_linked_accounts"), StringComparison.Ordinal);
        await _sync.RemoveLinkAsync("enr_1");
        Assert.Equal("[]", _database.GetPreference("bank_linked_accounts"));
    }

    [Fact]
    public async Task A_sync_sends_the_linked_names_again_for_a_phone_that_was_too_old_to_take_them()
    {
        _database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        SetUp();
        await Link();
        var first = LinkedNamesSent();

        await _sync.SyncAsync();

        // The same names under a new stamp, so they're past where that phone's last sync stopped.
        Assert.NotNull(first);
        Assert.NotEqual(first, LinkedNamesSent());
    }

    [Fact]
    public async Task A_bank_linked_before_the_phones_were_told_is_sent_on_the_next_sync_even_offline()
    {
        SetUp();
        await Link();
        _database.DeletePreference("bank_linked_accounts");
        _teller.Routes["/accounts"] = _ => throw new HttpRequestException("offline");

        await _sync.SyncAsync();

        Assert.Contains(Card, _database.GetPreference("bank_linked_accounts") ?? "", StringComparison.Ordinal);
    }

    [Fact]
    public void A_zip_without_both_files_or_with_a_key_that_does_not_fit_is_turned_away_plainly()
    {
        var (certificate, key) = TestCertificate.Pem();
        var (_, otherKey) = TestCertificate.Pem();

        using (var missing = TestCertificate.Zip(certificate, null))
        {
            Assert.Contains("certificate.pem and private_key.pem", _sync.UseZip(missing));
        }

        using (var mismatched = TestCertificate.Zip(certificate, otherKey))
        {
            Assert.Contains("couldn't be read together", _sync.UseZip(mismatched));
        }

        using (var notZip = new MemoryStream(Encoding.UTF8.GetBytes("not a zip")))
        {
            Assert.Contains("isn't a zip", _sync.UseZip(notZip));
        }

        var (old, oldKey) = TestCertificate.Pem(new DateTimeOffset(2020, 1, 1, 0, 0, 0, TimeSpan.Zero), new DateTimeOffset(2021, 1, 1, 0, 0, 0, TimeSpan.Zero));
        using (var expired = TestCertificate.Zip(old, oldKey))
        {
            Assert.Contains("ran out", _sync.UseZip(expired));
        }

        Assert.False(_sync.HasCertificate);
        using (var nested = TestCertificate.Zip(certificate, key, "teller/"))
        {
            Assert.StartsWith("Saved.", _sync.UseZip(nested));
        }

        Assert.True(_sync.HasCertificate);
    }

    [Fact]
    public void A_teller_account_finds_the_budget_account_it_already_is()
    {
        var account = new TellerAccount("acc_1", "enr_1", "The Fabrikam Credit Union", "Rewards Visa", "credit", "credit_card", "9876", true);
        (string, AccountKind)[] existing = [("Fabrikam Card", AccountKind.Card), ("Lucerne Card", AccountKind.Card), ("Fabrikam Checking", AccountKind.Checking)];

        Assert.Equal("Fabrikam Card", TellerMapping.DefaultName(account, AccountKind.Card, existing, []));
        Assert.Equal("Lucerne Card", TellerMapping.DefaultName(account with { Institution = "Lucerne Bank", LastFour = "0000" }, AccountKind.Card, existing, []));
        Assert.Equal("Card 9876 Plus", TellerMapping.DefaultName(account with { Institution = "Northwind Bank" }, AccountKind.Card, [("Card 9876 Plus", AccountKind.Card)], []));
        Assert.Equal("Northwind Bank Rewards Visa", TellerMapping.DefaultName(account with { Institution = "Northwind Bank", LastFour = "1111" }, AccountKind.Card, existing, []));
        Assert.Equal("Northwind Bank Rewards Visa 1111", TellerMapping.DefaultName(account with { Institution = "Northwind Bank", LastFour = "1111" }, AccountKind.Card, existing, ["Northwind Bank Rewards Visa"]));
    }

    [Fact]
    public async Task A_budget_name_changed_while_a_sync_runs_is_kept()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Lucerne Checking", AccountKind.Checking, 0, Today.AddDays(-5)));
        SetUp();
        await Link();

        // Settings changes what checking counts as while the sync is partway through reading it.
        _teller.Routes["/accounts/acc_chk/transactions"] = _ =>
        {
            Assert.StartsWith("Saved.", _sync.SetBudgetName("acc_chk", "Lucerne Checking"));
            return FakeTeller.Answer(HttpStatusCode.OK, "[]");
        };
        await _sync.SyncAsync();

        var accounts = Assert.Single(_sync.State.Links).Accounts;
        Assert.Equal("Lucerne Checking", accounts.Single(account => account.Id == "acc_chk").BudgetName);
        Assert.Equal(Card, accounts.Single(account => account.Id == "acc_card").BudgetName);
    }
}
