using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Money moved to the cushion is seen in a checking export or by bank sync. It counts once.</summary>
public sealed class CushionTests : IDisposable
{
    private static readonly DateOnly Set = new(2026, 11, 1);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CushionTests()
    {
        _database = new WaypointDatabase(_path);
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 100000, Set));
        _database.SaveBudgetAccount(new BudgetAccount("Cushion fund", AccountKind.Cushion, 50000, Set));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private long Cushion() => _database.GetCurrentAccounts(Set.AddDays(20)).Single(account => account.Kind == AccountKind.Cushion).BalanceCents;

    private static CheckingRow Fabrikam(DateOnly on, long cents) => new(on, "FABRIKAM INV TRANSFER 261106", -cents, CheckingKind.Other);

    private long Checking() => _database.GetCurrentAccounts(Set.AddDays(20)).Single(account => account.Kind == AccountKind.Checking).BalanceCents;

    [Fact]
    public void A_transfer_in_a_checking_export_moves_money_to_the_cushion_once()
    {
        _database.ImportChecking([Fabrikam(Set.AddDays(5), 12000)]);
        _database.ImportChecking([Fabrikam(Set.AddDays(5), 12000)]);

        Assert.Equal((88000, 62000), (Checking(), Cushion()));
    }

    [Fact]
    public void An_earlier_transfer_seen_again_with_a_new_one_counts_once()
    {
        _database.ImportChecking([Fabrikam(Set.AddDays(2), 5000)]);
        _database.ImportChecking([Fabrikam(Set.AddDays(2), 5000), Fabrikam(Set.AddDays(5), 12000)]);

        Assert.Equal(67000, Cushion());
    }

    [Fact]
    public void Two_transfers_of_the_same_amount_count_twice()
    {
        _database.ImportChecking([Fabrikam(Set.AddDays(5), 12000), Fabrikam(Set.AddDays(12), 12000)]);

        Assert.Equal(74000, Cushion());
    }

    [Fact]
    public void Another_checking_row_of_the_same_amount_is_not_taken_for_a_transfer()
    {
        _database.ImportChecking([new CheckingRow(Set.AddDays(4), "RENT PAYMENT", -12000, CheckingKind.Other)]);

        Assert.Equal((88000, 50000), (Checking(), Cushion()));
    }

    private static BankTransferRow Synced(string id, DateOnly on, long cents, string description = "FABRIKAM INV TRANSFER 261106") => new(id, on, cents, description);

    [Fact]
    public void A_transfer_bank_sync_saw_moves_money_to_the_cushion_like_an_export_row()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000)], Set.AddDays(6));

        Assert.Equal(62000, Cushion());
    }

    [Fact]
    public void Bank_sync_reading_the_same_rows_again_counts_them_once()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000)], Set.AddDays(6));
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000), Synced("txn_b", Set.AddDays(12), 12000)], Set.AddDays(13));
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000), Synced("txn_b", Set.AddDays(12), 12000)], Set.AddDays(13));

        Assert.Equal(74000, Cushion());
    }

    [Fact]
    public void The_same_transfer_in_a_checking_export_and_bank_sync_counts_once_whichever_came_first()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(6), 12000, "Fabrikam Inv Transfer")], Set.AddDays(7));
        _database.ImportChecking([Fabrikam(Set.AddDays(5), 12000)]);

        Assert.Equal((88000, 62000), (Checking(), Cushion()));
    }

    [Fact]
    public void A_deposit_email_already_in_the_cushion_keeps_bank_sync_from_counting_it_again()
    {
        _database.RecordBrokerageDeposit(12000, Set.AddDays(7));
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000)], Set.AddDays(6));
        var bankSyncOnly = Cushion();
        _database.ImportChecking([Fabrikam(Set.AddDays(5), 12000)]);

        Assert.Equal((50000, 50000), (bankSyncOnly, Cushion()));
    }

    [Fact]
    public void Other_money_bank_sync_saw_leave_checking_is_not_taken_for_a_cushion_transfer()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000, "RENT PAYMENT ACME APTS"), Synced("txn_b", Set.AddDays(6), 5000, "ONLINE TRANSFER TO LUCERNE SAVINGS")], Set.AddDays(7));

        Assert.Equal(50000, Cushion());
    }

    [Fact]
    public void A_cushion_balance_read_straight_from_the_bank_already_holds_what_bank_sync_saw_leave_checking()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 12000)], Set.AddDays(6));
        _database.SetBalanceFromBank("Cushion fund", AccountKind.Cushion, 62000, new DateTimeOffset(Set.AddDays(6).ToDateTime(new TimeOnly(9, 0))));

        Assert.Equal(62000, Cushion());
    }
}
