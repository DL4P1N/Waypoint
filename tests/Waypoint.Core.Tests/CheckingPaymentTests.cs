using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Card payments and savings transfers seen in checking and card exports, each counted once.</summary>
public sealed class CheckingPaymentTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CheckingPaymentTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    [Fact]
    public void A_card_payment_lowers_the_card_once()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 60000, new DateOnly(2026, 10, 30), 250000, 9, 3));
        var payment = new ImportedTransaction(new DateOnly(2026, 11, 1), "CONTOSO CARD PAYMENT 261101", 45000);

        _database.AddCardPayments("Contoso Card", [payment]);
        _database.AddCardPayments("Contoso Card", [payment]);

        var card = _database.GetBudgetAccounts().Single();
        Assert.Equal(60000 - 45000, _database.GetCardBalance(card, new DateOnly(2026, 11, 3)));
    }

    [Fact]
    public void A_card_payment_in_a_checking_export_counts_once()
    {
        SaveCheckingAndCard();

        _database.ImportChecking([ExportedPayment()]);
        _database.ImportChecking([ExportedPayment()]);

        Assert.Equal((100000 - 45000, 60000 - 45000), Balances());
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

        // The checking export for the same payment changes nothing more.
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
