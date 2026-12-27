using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Whether scheduled savings transfers and investing purchases were seen happening.</summary>
public sealed class TransferCheckTests : IDisposable
{
    // A Friday. Looking back 35 days reaches Oct 16, so only the Nov 3 and Nov 10 dates are checked.
    private static readonly DateOnly Today = new(2026, 11, 20);
    private static readonly DateOnly AddedLongAgo = new(2026, 9, 1);
    private static readonly ScheduledItem Transfer = new("Fabrikam transfer", -10000, [3], Id: 1);
    private static readonly ScheduledItem Investing = new("Invest in index fund", -5000, [10], Id: 2);
    private static readonly ScheduledItem Phone = new("Phone bill", -4500, [12], Id: 3);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;

    public TransferCheckTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private static Dictionary<long, DateOnly> Added(DateOnly day) => new() { [1] = day, [2] = day, [3] = day };

    private static TransferSighting Checking(int day, long cents, string description) => new(new DateOnly(2026, 11, day), cents, description, false);

    private static IReadOnlyList<TransferStatus> Check(DateOnly today, IReadOnlyList<TransferSighting> sightings, DateOnly? through, DateOnly? added = null) =>
        TransferCheck.Check(today, [Transfer, Investing, Phone], Added(added ?? AddedLongAgo), sightings, through);

    [Fact]
    public void A_transfer_in_the_checking_export_is_confirmed_and_one_the_export_covers_without_it_is_missed()
    {
        var statuses = Check(Today, [Checking(4, 10000, "FABRIKAM INV TRANSFER")], new DateOnly(2026, 11, 18));

        Assert.Equal(
            [
                ("Fabrikam transfer", new DateOnly(2026, 11, 3), TransferState.Confirmed, "Seen in the checking export Nov 4"),
                ("Invest in index fund", new DateOnly(2026, 11, 10), TransferState.Missed, "Not in the checking export through Nov 18"),
            ],
            statuses.Select(status => (status.Label, status.Due, status.State, status.Note)));
        Assert.False(statuses[0].Investing);
        Assert.True(statuses[1].Investing);
    }

    [Fact]
    public void A_fabrikam_deposit_email_confirms_a_transfer()
    {
        var statuses = Check(Today, [new TransferSighting(new DateOnly(2026, 11, 11), 5000, "Fabrikam deposit", true)], null);

        var investing = statuses.Single(status => status.Label == Investing.Label);
        Assert.Equal((TransferState.Confirmed, "Seen in an older brokerage deposit email Nov 11"), (investing.State, investing.Note));
    }

    [Fact]
    public void Without_any_source_it_says_it_cant_tell_instead_of_calling_it_missed()
    {
        var statuses = Check(Today, [], null);

        Assert.All(statuses, status => Assert.Equal(TransferState.NotSeenYet, status.State));
        Assert.All(statuses, status => Assert.Contains("can't tell", status.Note));

        var section = TransferCheck.Section(statuses, null, false);
        Assert.Contains("Nothing to check these against yet", section.Rows[^2].Label);
        Assert.Contains("Purchases inside your brokerage aren't read", section.Rows[^1].Label);
    }

    [Fact]
    public void An_export_that_stops_before_the_grace_period_ends_cant_show_a_miss()
    {
        var statuses = Check(Today, [], new DateOnly(2026, 11, 12));

        var investing = statuses.Single(status => status.Label == Investing.Label);
        Assert.Equal((TransferState.NotSeenYet, "Checking exports only go through Nov 12, so I can't tell yet"), (investing.State, investing.Note));
        Assert.Equal(TransferState.Missed, statuses.Single(status => status.Label == Transfer.Label).State);
    }

    [Fact]
    public void A_recent_transfer_gets_a_few_days_before_it_can_be_missed()
    {
        var statuses = Check(new DateOnly(2026, 11, 13), [], new DateOnly(2026, 11, 13));

        var investing = statuses.Last(status => status.Label == Investing.Label);
        Assert.Equal(new DateOnly(2026, 11, 10), investing.Due);
        Assert.Equal((TransferState.NotSeenYet, "Transfers can take a few business days"), (investing.State, investing.Note));
    }

    [Fact]
    public void A_bill_of_the_same_amount_isnt_taken_for_a_transfer()
    {
        var statuses = Check(Today, [Checking(3, 10000, "RENT PAYMENT ACME APTS")], new DateOnly(2026, 11, 18));

        Assert.Equal(TransferState.Missed, statuses.Single(status => status.Label == Transfer.Label).State);
        Assert.DoesNotContain(statuses, status => status.Label == Phone.Label);
    }

    [Fact]
    public void A_word_from_the_transfers_name_or_a_close_amount_still_matches_and_each_row_counts_once()
    {
        var twice = new ScheduledItem("Cushion top up", -2000, [3, 4], Id: 4);
        var statuses = TransferCheck.Check(Today, [twice], new Dictionary<long, DateOnly>(), [Checking(4, 2050, "ONLINE CUSHION TOP UP")], new DateOnly(2026, 11, 18));

        Assert.Equal([TransferState.Confirmed, TransferState.Missed], statuses.Select(status => status.State));
    }

    [Fact]
    public void Dates_before_a_transfer_was_added_arent_checked()
    {
        var statuses = Check(Today, [], new DateOnly(2026, 11, 18), added: new DateOnly(2026, 11, 5));

        Assert.Equal([Investing.Label], statuses.Select(status => status.Label));
    }

    private IReadOnlyList<CashFlow> Forecast(DateOnly today) =>
        BudgetMath.Flows(today, 45, _database.GetForecastSchedule(today), [], _database.GetPayDeposits());

    private void SeedSavingsOnTheThird()
    {
        // $350.00 in checking on Dec 30, $100.00 to savings on the 3rd, paid on the 6th.
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 35000, new DateOnly(2026, 12, 30)));
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -10000, [3]), AddedLongAgo);
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [6]), AddedLongAgo);
    }

    [Fact]
    public void A_transfer_seen_leaving_early_is_out_of_the_forecast_once()
    {
        SeedSavingsOnTheThird();
        var today = new DateOnly(2026, 12, 31);
        var third = new DateOnly(2027, 1, 3);

        // Not seen, it's still expected.
        Assert.Contains(Forecast(today), flow => flow.Date == third && flow.Cents == -10000);

        // Jan 3 is a Sunday, so it was sent on Dec 31, and the checking export shows it.
        _database.ImportChecking([new CheckingRow(today, "TRANSFER TO NORTHWIND SAVINGS", -10000, CheckingKind.Other)]);

        var flows = Forecast(today);
        Assert.DoesNotContain(flows, flow => flow.Date == third);
        Assert.Single(flows, flow => flow.Label == "Savings transfer" && flow.Date == new DateOnly(2027, 2, 3));
        var checking = _database.GetCurrentAccounts(today).Single(account => account.Kind == AccountKind.Checking).BalanceCents;
        Assert.Equal(25000, checking);
        Assert.Equal(25000, BudgetMath.UntilPayday(checking, today, _database.GetForecastSchedule(today), [], _database.GetPayDeposits()).LowestCents);
        Assert.Contains("$200.00", _database.CheckAffordable(5000, null, today).Text);

        // Once the 3rd has passed it's confirmed by the same row, and February's is still expected once.
        var after = new DateOnly(2027, 1, 4);
        var status = Assert.Single(_database.GetTransferStatuses(after), status => status.Due == third);
        Assert.Equal(TransferState.Confirmed, status.State);
        Assert.Single(Forecast(after), flow => flow.Label == "Savings transfer" && flow.Date == new DateOnly(2027, 2, 3));
    }

    [Fact]
    public void One_early_transfer_takes_only_one_date_out_of_the_forecast()
    {
        // Weekly on Mondays: the one row seen on Saturday Jan 2 stands for Monday Jan 4, and Jan 11 is still expected.
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 35000, new DateOnly(2026, 12, 30)));
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -10000, [], false, PayPattern.Weekly, new DateOnly(2026, 12, 28)), new DateOnly(2026, 12, 29));
        _database.ImportChecking([new CheckingRow(new DateOnly(2027, 1, 2), "TRANSFER TO NORTHWIND SAVINGS", -10000, CheckingKind.Other)]);

        var flows = Forecast(new DateOnly(2027, 1, 2)).Where(flow => flow.Date <= new DateOnly(2027, 1, 18)).Select(flow => flow.Date).ToList();

        Assert.Equal([new DateOnly(2027, 1, 11), new DateOnly(2027, 1, 18)], flows);
    }

    [Fact]
    public void A_row_that_confirmed_a_past_transfer_doesnt_stand_for_the_next_one_too()
    {
        // Twice a month, on the 28th and the 31st: the row on Dec 29 is the 28th's, so the 31st is still expected.
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 35000, new DateOnly(2026, 12, 20)));
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -10000, [28, 31]), AddedLongAgo);
        _database.ImportChecking([new CheckingRow(new DateOnly(2026, 12, 29), "TRANSFER TO NORTHWIND SAVINGS", -10000, CheckingKind.Other)]);

        Assert.Contains(Forecast(new DateOnly(2026, 12, 30)), flow => flow.Date == new DateOnly(2026, 12, 31) && flow.Cents == -10000);
    }

    [Fact]
    public void The_budget_shows_transfers_and_coming_up_says_how_the_last_one_went()
    {
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [3]), AddedLongAgo);
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [10, 25], true), AddedLongAgo);
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 50000, new DateOnly(2026, 11, 1)));
        _database.ImportChecking([
            new CheckingRow(new DateOnly(2026, 11, 4), "FABRIKAM INV TRANSFER", -10000, CheckingKind.Other),
            new CheckingRow(new DateOnly(2026, 11, 17), "CARD PURCHASE 11/17 KROGER", -2500, CheckingKind.Spending),
        ]);

        var report = _database.GetBudgetReport(Today);

        var transfers = report.Single(section => section.Title == "TRANSFERS");
        Assert.Equal(("Fabrikam transfer, Nov 3: Confirmed. Seen in the checking export Nov 4.", "$100.00"), (transfers.Rows[0].Label, transfers.Rows[0].Value));
        Assert.Equal("Checked against checking exports through Nov 17.", transfers.Rows[^1].Label);
        var coming = report.Single(section => section.Title == "COMING UP");
        Assert.Contains(coming.Rows, row => row.Label == "Fabrikam transfer, Dec 3 (last one, Nov 3: confirmed)");
    }

    [Fact]
    public void A_fabrikam_deposit_from_email_is_kept_for_matching()
    {
        _database.AddScheduledItem(new ScheduledItem("Invest in index fund", -5000, [10]), AddedLongAgo);
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam cushion", AccountKind.Cushion, 50000, new DateOnly(2026, 11, 1)));

        _database.RecordBrokerageDeposit(5000, new DateOnly(2026, 11, 11));

        var status = Assert.Single(_database.GetTransferStatuses(Today));
        Assert.Equal(TransferState.Confirmed, status.State);
        Assert.Equal("Checked against older brokerage deposit emails.", _database.GetTransferSection(Today).Rows[^2].Label);
    }

    [Fact]
    public void A_typed_paycheck_isnt_a_checking_export()
    {
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [10, 25], true), AddedLongAgo);
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [3]), AddedLongAgo);
        _database.ConfirmPayTyped(85000, new DateOnly(2026, 11, 10));

        var status = Assert.Single(_database.GetTransferStatuses(Today));
        Assert.Equal(TransferState.NotSeenYet, status.State);
        Assert.Contains("No checking export", status.Note);
    }

    [Fact]
    public void A_bill_added_today_starts_from_today()
    {
        _database.SetBill("Savings transfer", 2500, "monthly", ["3"], null, null, Today);

        Assert.Empty(_database.GetTransferStatuses(Today));
        Assert.Empty(_database.GetTransferSection(Today).Rows);
    }

    private static TransferSighting Synced(int day, long cents, string description, string id = "txn_t1") =>
        new(new DateOnly(2026, 11, day), cents, description, false, id);

    [Fact]
    public void A_transfer_bank_sync_saw_leave_checking_is_confirmed_by_the_same_rules_as_an_export()
    {
        var statuses = Check(Today, [Synced(4, 10000, "ONLINE TRANSFER TO FABRIKAM"), Synced(11, 5000, "RENT PAYMENT ACME APTS", "txn_t2")], null);

        var transfer = statuses.Single(status => status.Label == Transfer.Label);
        Assert.Equal((TransferState.Confirmed, "Seen in bank sync Nov 4"), (transfer.State, transfer.Note));
        Assert.Equal("txn_t1", transfer.Seen?.BankSyncId);

        // Rent of the investing amount reads as nothing like a transfer, so it can't confirm it.
        Assert.Equal(TransferState.NotSeenYet, statuses.Single(status => status.Label == Investing.Label).State);
    }

    [Fact]
    public void The_same_transfer_in_a_checking_export_and_bank_sync_counts_once()
    {
        var twice = new ScheduledItem("Cushion top up", -2000, [3, 4], Id: 4);
        var statuses = TransferCheck.Check(
            Today, [twice], new Dictionary<long, DateOnly>(),
            [Checking(4, 2000, "ONLINE CUSHION TOP UP"), Synced(5, 2000, "ONLINE CUSHION TOP UP")],
            new DateOnly(2026, 11, 18));

        Assert.Equal([TransferState.Confirmed, TransferState.Missed], statuses.Select(status => status.State));
        Assert.Equal("Seen in the checking export Nov 4", statuses[0].Note);
    }

    [Fact]
    public void Bank_sync_and_an_export_join_only_for_the_same_cents_a_couple_of_days_apart_each_row_once()
    {
        var joined = TransferCheck.Join([
            Checking(4, 2000, "ONLINE CUSHION TOP UP"),
            Synced(6, 2000, "ONLINE CUSHION TOP UP", "txn_a"),
            Synced(6, 2000, "ONLINE CUSHION TOP UP", "txn_b"),
            Synced(4, 2001, "ONLINE CUSHION TOP UP", "txn_c"),
            Synced(12, 2000, "ONLINE CUSHION TOP UP", "txn_d"),
            new TransferSighting(new DateOnly(2026, 11, 5), 2000, "Fabrikam deposit", true),
        ]);

        Assert.Equal([null, "txn_b", "txn_c", "txn_d", null], joined.Select(sighting => sighting.BankSyncId));
    }

    [Fact]
    public void The_section_names_bank_sync_as_a_source()
    {
        var statuses = Check(Today, [], null);

        Assert.Equal("Checked against bank sync through Nov 20.", TransferCheck.Section(statuses, null, false, Today).Rows[^2].Label);
        Assert.Equal(
            "Checked against checking exports through Nov 18, bank sync through Nov 20 and older brokerage deposit emails.",
            TransferCheck.Section(statuses, new DateOnly(2026, 11, 18), true, Today).Rows[^2].Label);
        Assert.Equal(
            "Nothing to check these against yet. Import a checking CSV or link checking with bank sync.",
            TransferCheck.Section(statuses, null, false).Rows[^2].Label);
    }

    [Fact]
    public void A_transfer_bank_sync_confirms_says_added_to_your_cushion_once()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 50000, new DateOnly(2026, 11, 1)));
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [17]), new DateOnly(2026, 11, 1));

        _database.RecordBankTransfers([new BankTransferRow("txn_t1", new DateOnly(2026, 11, 18), 10000, "FABRIKAM INV TRANSFER")], Today);

        var status = Assert.Single(_database.GetTransferStatuses(Today));
        Assert.Equal((TransferState.Confirmed, "Seen in bank sync Nov 18"), (status.State, status.Note));
        Assert.Equal("Checked against bank sync through Nov 20.", _database.GetTransferSection(Today).Rows[^1].Label);

        var alert = Assert.Single(_database.TakeTransferAlerts(Today));
        Assert.Equal(("$100.00 deposit", "Added to your cushion"), TransferCheck.Alert(alert));
        Assert.Empty(_database.TakeTransferAlerts(Today));

        // The next sync brings the same row again; it's still one row and still told.
        _database.RecordBankTransfers([new BankTransferRow("txn_t1", new DateOnly(2026, 11, 18), 10000, "FABRIKAM INV TRANSFER")], Today.AddDays(1));
        Assert.Empty(_database.TakeTransferAlerts(Today.AddDays(1)));
        Assert.Single(BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Rows);
    }

    [Fact]
    public void A_transfer_a_checking_export_already_shows_isnt_confirmed_or_announced_again_by_bank_sync()
    {
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [17]), new DateOnly(2026, 11, 1));
        _database.ImportChecking([new CheckingRow(new DateOnly(2026, 11, 18), "FABRIKAM INV TRANSFER", -10000, CheckingKind.Other)]);

        _database.RecordBankTransfers([new BankTransferRow("txn_t1", new DateOnly(2026, 11, 19), 10000, "ONLINE TRANSFER TO FABRIKAM")], Today);

        var status = Assert.Single(_database.GetTransferStatuses(Today));
        Assert.Equal((TransferState.Confirmed, "Seen in the checking export Nov 18"), (status.State, status.Note));
        Assert.Empty(_database.TakeTransferAlerts(Today));
    }

    [Fact]
    public void An_old_transfer_found_on_the_first_bank_sync_is_confirmed_without_an_alert()
    {
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [3]), AddedLongAgo);

        _database.RecordBankTransfers([new BankTransferRow("txn_t1", new DateOnly(2026, 11, 4), 10000, "ONLINE TRANSFER TO FABRIKAM")], Today);

        Assert.Equal(TransferState.Confirmed, Assert.Single(_database.GetTransferStatuses(Today)).State);
        Assert.Empty(_database.TakeTransferAlerts(Today));
    }

    [Fact]
    public void A_confirmed_transfer_to_savings_says_nothing_since_the_old_emails_only_ever_told_of_the_brokerage()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Savings", AccountKind.Savings, 100000, new DateOnly(2026, 11, 1)));
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 50000, new DateOnly(2026, 11, 1)));
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -20000, [17]), new DateOnly(2026, 11, 1));

        _database.RecordBankTransfers([new BankTransferRow("txn_s1", new DateOnly(2026, 11, 18), 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS")], Today);

        Assert.Equal(TransferState.Confirmed, Assert.Single(_database.GetTransferStatuses(Today)).State);
        Assert.Empty(_database.TakeTransferAlerts(Today));
    }

    [Fact]
    public void A_brokerage_transfer_says_nothing_when_it_doesnt_raise_the_cushion()
    {
        _database.AddScheduledItem(new ScheduledItem("Fabrikam transfer", -10000, [17]), new DateOnly(2026, 11, 1));
        _database.RecordBankTransfers([new BankTransferRow("txn_t1", new DateOnly(2026, 11, 18), 10000, "FABRIKAM INV TRANSFER")], Today);

        // No cushion to raise yet.
        Assert.Empty(_database.TakeTransferAlerts(Today));

        // A cushion balance set after the transfer already holds it, so it isn't added and isn't announced.
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 60000, new DateOnly(2026, 11, 19)));
        Assert.Empty(_database.TakeTransferAlerts(Today));

        // Wording that isn't the brokerage's confirms the transfer by its name but isn't cushion money.
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 50000, new DateOnly(2026, 11, 1)));
        _database.RecordBankTransfers([new BankTransferRow("txn_t1", new DateOnly(2026, 11, 18), 10000, "ONLINE TRANSFER TO FABRIKAM")], Today);
        Assert.Equal(TransferState.Confirmed, Assert.Single(_database.GetTransferStatuses(Today)).State);
        Assert.Empty(_database.TakeTransferAlerts(Today));
    }

    [Fact]
    public void A_bank_sync_row_of_money_back_from_savings_is_never_taken_for_a_transfer()
    {
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -5000, [17]), new DateOnly(2026, 11, 1));

        _database.RecordBankTransfers([new BankTransferRow("txn_b1", new DateOnly(2026, 11, 18), -5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS")], Today);

        Assert.NotEqual(TransferState.Confirmed, Assert.Single(_database.GetTransferStatuses(Today)).State);
    }

    [Fact]
    public void Bank_sync_rows_older_than_the_check_looks_drop_off()
    {
        _database.RecordBankTransfers(
            [
                new BankTransferRow("txn_old", new DateOnly(2026, 9, 1), 10000, "ONLINE TRANSFER TO FABRIKAM"),
                new BankTransferRow("txn_new", new DateOnly(2026, 11, 18), 10000, "ONLINE TRANSFER TO FABRIKAM"),
            ],
            Today);

        var kept = BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey));
        Assert.Equal(["txn_new"], kept.Rows.Select(row => row.Id));
        Assert.Equal(Today, kept.Through);
    }

    [Fact]
    public void Money_bank_sync_saw_go_to_the_cushion_or_savings_months_ago_stays_in_their_balances()
    {
        var set = new DateOnly(2026, 9, 1);
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 50000, set));
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Savings", AccountKind.Savings, 100000, set));
        _database.RecordBankTransfers(
            [
                new BankTransferRow("txn_a", new DateOnly(2026, 9, 3), 10000, "FABRIKAM INV TRANSFER"),
                new BankTransferRow("txn_b", new DateOnly(2026, 9, 4), 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"),
                new BankTransferRow("txn_c", new DateOnly(2026, 9, 5), -5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS"),
                new BankTransferRow("txn_rent", new DateOnly(2026, 9, 2), 90000, "RENT ACME APTS"),
            ],
            new DateOnly(2026, 9, 6));

        // Syncs carry on for months, and neither balance is typed again.
        _database.RecordBankTransfers([new BankTransferRow("txn_d", new DateOnly(2026, 11, 3), 10000, "Fabrikam Inv Transfer")], new DateOnly(2026, 11, 5));
        _database.RecordBankTransfers([], Today);

        long Balance(AccountKind kind) => _database.GetCurrentAccounts(Today).Single(account => account.Kind == kind).BalanceCents;
        Assert.Equal(50000 + 10000 + 10000, Balance(AccountKind.Cushion));
        Assert.Equal(100000 + 20000 - 5000, Balance(AccountKind.Savings));

        // Only what still moves a balance is kept that long, and a balance typed again holds the rest.
        IEnumerable<string> Kept() => BankTransfers.Parse(_database.GetPreference(BankTransfers.PreferenceKey)).Rows.Select(row => row.Id).Order();
        Assert.Equal(["txn_a", "txn_b", "txn_c", "txn_d"], Kept());
        foreach (var account in _database.GetBudgetAccounts())
        {
            _database.SaveBudgetAccount(account with { UpdatedOn = new DateOnly(2026, 11, 10) });
        }

        _database.RecordBankTransfers([], Today);
        Assert.Equal(["txn_d"], Kept());
    }

    private static TransferSighting ToCushion(int day, long cents, string id) => new(new DateOnly(2026, 11, day), cents, "FABRIKAM INV TRANSFER", false, id);

    private static TransferSighting Email(int day, long cents) => new(new DateOnly(2026, 11, day), cents, "Fabrikam deposit", true);

    [Fact]
    public void Money_bank_sync_saw_go_to_the_cushion_counts_after_the_balance_day_like_an_export_row()
    {
        var after = new DateOnly(2026, 11, 4);

        Assert.Equal(12000, TransferCheck.CushionMoved(after, [ToCushion(5, 12000, "txn_a")]));
        Assert.Equal(12000, TransferCheck.CushionMoved(after, [Checking(5, 12000, "FABRIKAM INV TRANSFER")]));
        Assert.Equal(0, TransferCheck.CushionMoved(after, [ToCushion(4, 12000, "txn_a")]));
        Assert.Equal(24000, TransferCheck.CushionMoved(after, [ToCushion(5, 12000, "txn_a"), ToCushion(12, 12000, "txn_b")]));
    }

    [Fact]
    public void The_same_money_in_an_export_and_bank_sync_moves_the_cushion_once_by_the_two_day_rule()
    {
        var after = new DateOnly(2026, 11, 4);

        Assert.Equal(12000, TransferCheck.CushionMoved(after, [Checking(5, 12000, "FABRIKAM INV TRANSFER"), ToCushion(7, 12000, "txn_a")]));
        Assert.Equal(24000, TransferCheck.CushionMoved(after, [Checking(5, 12000, "FABRIKAM INV TRANSFER"), ToCushion(8, 12000, "txn_a")]));
        Assert.Equal(24001, TransferCheck.CushionMoved(after, [Checking(5, 12000, "FABRIKAM INV TRANSFER"), ToCushion(5, 12001, "txn_a")]));
    }

    [Fact]
    public void A_deposit_email_already_in_the_cushion_stands_in_for_one_row_from_either_source()
    {
        var after = new DateOnly(2026, 11, 4);

        Assert.Equal(0, TransferCheck.CushionMoved(after, [ToCushion(5, 12000, "txn_a"), Email(8, 12000)]));
        Assert.Equal(0, TransferCheck.CushionMoved(after, [Checking(5, 12000, "FABRIKAM INV TRANSFER"), ToCushion(6, 12000, "txn_a"), Email(8, 12000)]));
        Assert.Equal(12000, TransferCheck.CushionMoved(after, [ToCushion(5, 12000, "txn_a"), ToCushion(6, 12000, "txn_b"), Email(8, 12000)]));
        Assert.Equal(12000, TransferCheck.CushionMoved(after, [ToCushion(5, 12000, "txn_a"), Email(10, 12000)]));
    }

    private static TransferSighting ToSavings(int day, long cents, string id) => new(new DateOnly(2026, 11, day), cents, "ONLINE TRANSFER TO NORTHWIND SAVINGS", false, id);

    [Fact]
    public void Money_moved_to_savings_counts_after_the_balance_day_and_the_same_money_in_an_export_and_bank_sync_once()
    {
        var after = new DateOnly(2026, 11, 4);

        Assert.Equal(20000, TransferCheck.SavingsMoved(after, [ToSavings(5, 20000, "txn_a")]));
        Assert.Equal(15000, TransferCheck.SavingsMoved(after, [ToSavings(5, 20000, "txn_a"), ToSavings(6, -5000, "txn_b")]));
        Assert.Equal(0, TransferCheck.SavingsMoved(after, [ToSavings(4, 20000, "txn_a")]));
        Assert.Equal(20000, TransferCheck.SavingsMoved(after, [Checking(5, 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"), ToSavings(7, 20000, "txn_a")]));
        Assert.Equal(40000, TransferCheck.SavingsMoved(after, [Checking(5, 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"), ToSavings(8, 20000, "txn_a")]));
        Assert.Equal(-5000, TransferCheck.SavingsMoved(after, [Checking(6, -5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS"), ToSavings(6, -5000, "txn_b")]));

        // An export row on the balance day is already in the balance, and so is the bank sync row it stands for.
        Assert.Equal(0, TransferCheck.SavingsMoved(after, [Checking(4, 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"), ToSavings(5, 20000, "txn_a")]));
    }

    [Fact]
    public void The_cushion_rows_counted_are_the_ones_cushion_moved_adds()
    {
        var counted = TransferCheck.CushionCounted(new DateOnly(2026, 11, 4), [ToCushion(5, 12000, "txn_a"), ToCushion(6, 12000, "txn_b"), Email(8, 12000)]);

        Assert.Equal(["txn_b"], counted.Select(sighting => sighting.BankSyncId));
    }

    [Fact]
    public void A_transfer_the_export_doesnt_show_reads_as_not_seen_yet_rather_than_missed()
    {
        Assert.Equal("Not seen yet", TransferCheck.StateText(TransferState.Missed));
        Assert.Equal("Not seen yet", TransferCheck.StateText(TransferState.NotSeenYet));
    }
}
