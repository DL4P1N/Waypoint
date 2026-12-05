using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>Northwind Bank alerts, in wording a checking bank might use.</summary>
public sealed class CheckingAlertTests : IDisposable
{
    private const string Deposit = """
        A deposit reached your account ending 1234.
        Amount deposited: $200.00
        From: FABRIKAM INV TRANSFER 261102
        New available balance: $40.00
        Sign in to see details.
        """;

    private const string BelowZero = """
        Heads up: your available balance is -$150.00
        in the account ending 1234,
        checked 11/02/2026 at 6:10 AM.
        """;

    private const string Summary = """
        Your daily summary
        Account ending 1234
        Money out
        TAILSPIN PAY PAYMENT 261031 $8.25
        CONTOSO CARD PAYMENT 261101 $450.00
        TAILSPIN PAY PAYMENT 261031 $6.40
        """;

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CheckingAlertTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    [Fact]
    public void The_available_balance_is_read_from_deposits_and_low_balance_alerts()
    {
        Assert.Equal(4000, AlertParser.ReadAvailableBalance(Deposit));
        Assert.Equal(-15000, AlertParser.ReadAvailableBalance(BelowZero));
        Assert.Null(AlertParser.ReadAvailableBalance(Summary));
        Assert.True(AlertParser.IsCheckingAlert("alerts@notify.northwind.example.com"));
    }

    [Fact]
    public void Only_card_payments_are_taken_from_the_summary_dated_by_their_line()
    {
        var payment = Assert.Single(AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)));

        Assert.Equal("Contoso Card", payment.Account);
        Assert.Equal(45000, payment.Payment.AmountCents);
        Assert.Equal(new DateOnly(2026, 11, 1), payment.Payment.Date);
    }

    [Fact]
    public void An_alert_sets_checking_unless_a_newer_balance_is_already_kept()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 61000, new DateOnly(2026, 11, 2)));

        Assert.True(_database.SetCheckingFromAlert(4000, At(2026, 11, 2, 9)));
        Assert.Equal(4000, _database.GetBudgetAccounts().Single().BalanceCents);

        Assert.False(_database.SetCheckingFromAlert(50000, At(2026, 11, 1, 23)));
        Assert.Equal(4000, _database.GetBudgetAccounts().Single().BalanceCents);
    }

    [Fact]
    public void Alerts_on_the_same_day_keep_the_newest_balance_even_when_read_out_of_order()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 61000, new DateOnly(2026, 11, 1)));

        Assert.True(_database.SetCheckingFromAlert(3000, At(2026, 11, 2, 15)));
        Assert.False(_database.SetCheckingFromAlert(9000, At(2026, 11, 2, 8)));
        Assert.Equal(3000, _database.GetBudgetAccounts().Single().BalanceCents);

        // A balance typed in that day stands against an alert from before it, and gives way to one from after.
        _database.SaveBudgetAccount(_database.GetBudgetAccounts().Single() with { BalanceCents = 2500, SetAt = At(2026, 11, 2, 16) });
        Assert.False(_database.SetCheckingFromAlert(7000, At(2026, 11, 2, 15, 30)));
        Assert.True(_database.SetCheckingFromAlert(2000, At(2026, 11, 2, 17)));
        Assert.Equal(2000, _database.GetBudgetAccounts().Single().BalanceCents);
    }

    private static DateTimeOffset At(int year, int month, int day, int hour, int minute = 0) =>
        new DateTimeOffset(new DateTime(year, month, day, hour, minute, 0, DateTimeKind.Local));

    [Fact]
    public void A_card_payment_from_the_summary_lowers_the_card_once()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 60000, new DateOnly(2026, 10, 30), 250000, 9, 3));
        var (account, payment) = AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)).Single();

        _database.AddCardPayments(account, [payment]);
        _database.AddCardPayments(account, [payment]);

        var card = _database.GetBudgetAccounts().Single();
        Assert.Equal(60000 - 45000, _database.GetCardBalance(card, new DateOnly(2026, 11, 3)));
    }

    [Fact]
    public void A_card_payment_from_the_summary_comes_out_of_checking_once()
    {
        SaveCheckingAndCard();
        var (account, payment) = AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)).Single();

        _database.AddCardPaymentFromChecking(account, payment);
        _database.AddCardPaymentFromChecking(account, payment);

        Assert.Equal((100000 - 45000, 60000 - 45000), Balances());
    }

    [Fact]
    public void The_exported_checking_row_replaces_the_alerts_payment_so_it_counts_once()
    {
        SaveCheckingAndCard();
        var (account, payment) = AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)).Single();
        _database.AddCardPaymentFromChecking(account, payment);

        _database.ImportChecking([ExportedPayment()]);
        _database.ImportChecking([ExportedPayment()]);

        Assert.Equal((100000 - 45000, 60000 - 45000), Balances());
    }

    [Fact]
    public void An_alert_read_after_the_export_takes_nothing_more_from_checking()
    {
        SaveCheckingAndCard();
        _database.ImportChecking([ExportedPayment()]);

        var (account, payment) = AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)).Single();
        _database.AddCardPaymentFromChecking(account, payment);

        Assert.Equal((100000 - 45000, 60000 - 45000), Balances());
    }

    [Fact]
    public void A_checking_balance_set_after_the_payment_already_has_it()
    {
        SaveCheckingAndCard();
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 55000, new DateOnly(2026, 11, 2)));

        var (account, payment) = AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)).Single();
        _database.AddCardPaymentFromChecking(account, payment);

        Assert.Equal((55000, 60000 - 45000), Balances());
    }

    [Fact]
    public void Two_cards_paid_the_same_amount_both_come_out_of_checking()
    {
        SaveCheckingAndCard();
        _database.SaveBudgetAccount(new BudgetAccount("Lucerne Card", AccountKind.Card, 50000, new DateOnly(2026, 10, 30), 250000, 9, 3));

        _database.AddCardPaymentFromChecking("Contoso Card", new ImportedTransaction(new DateOnly(2026, 11, 1), "CONTOSO CARD PAYMENT 261101", 45000));
        _database.AddCardPaymentFromChecking("Lucerne Card", new ImportedTransaction(new DateOnly(2026, 11, 1), "LUCERNE CARD PAYMENT 261101", 45000));

        Assert.Equal(100000 - 90000, Checking());
    }

    [Fact]
    public void A_payment_in_the_cards_own_export_comes_out_of_checking_but_a_rewards_credit_does_not()
    {
        SaveCheckingAndCard();
        const string export = """
            Posted On,Purchase Date,Category,Description,Amount
            11/01/2026,11/01/2026,Payments,AUTOPAY STATEMENT BALANCE,-450.00
            11/02/2026,11/02/2026,Rewards,REWARD CREDIT,-5.00
            """;

        _database.ImportStatement(export);
        _database.ImportStatement(export);
        Assert.Equal((100000 - 45000, 60000 - 45000 - 500), Balances());

        // The checking alert and then the checking export for the same payment change nothing more.
        var (account, payment) = AlertParser.ReadCardPayments(Summary, new DateOnly(2026, 11, 3)).Single();
        _database.AddCardPaymentFromChecking(account, payment);
        _database.ImportChecking([ExportedPayment()]);
        Assert.Equal((100000 - 45000, 60000 - 45000 - 500), Balances());
    }

    [Fact]
    public void Two_identical_payments_in_one_card_export_both_come_out_of_checking()
    {
        SaveCheckingAndCard();
        _database.ImportStatement("""
            Posted On,Purchase Date,Category,Description,Amount
            11/01/2026,11/01/2026,Payments,ONLINE PAYMENT THANK YOU,-100.00
            11/01/2026,11/01/2026,Payments,ONLINE PAYMENT THANK YOU,-100.00
            """);

        Assert.Equal(100000 - 20000, Checking());
    }

    [Fact]
    public void A_transfer_to_savings_moves_money_without_changing_net_worth()
    {
        SaveCheckingAndCard();
        _database.SaveBudgetAccount(new BudgetAccount("Northwind savings", AccountKind.Savings, 10000, new DateOnly(2026, 10, 30)));

        _database.ImportChecking([
            new CheckingRow(new DateOnly(2026, 11, 1), "ONLINE TRANSFER TO NORTHWIND SAVINGS", -20000, CheckingKind.Other),
            new CheckingRow(new DateOnly(2026, 11, 2), "ONLINE TRANSFER FROM NORTHWIND SAVINGS", 5000, CheckingKind.Other),
        ]);

        var savings = _database.GetCurrentAccounts(new DateOnly(2026, 11, 3)).Single(found => found.Kind == AccountKind.Savings).BalanceCents;
        Assert.Equal((100000 - 15000, 10000 + 15000), (Checking(), savings));
    }

    private void SaveCheckingAndCard()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 100000, new DateOnly(2026, 10, 30)));
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 60000, new DateOnly(2026, 10, 30), 250000, 9, 3));
    }

    private static CheckingRow ExportedPayment() =>
        new(new DateOnly(2026, 11, 2), "CONTOSO CARD PAYMENT 261101", -45000, CheckingKind.CardPayment, "Contoso Card");

    private long Checking() =>
        _database.GetCurrentAccounts(new DateOnly(2026, 11, 3)).Single(account => account.Kind == AccountKind.Checking).BalanceCents;

    private (long Checking, long Card) Balances() =>
        (Checking(), _database.GetCurrentAccounts(new DateOnly(2026, 11, 3)).Single(account => account.Name == "Contoso Card").BalanceCents);
}
