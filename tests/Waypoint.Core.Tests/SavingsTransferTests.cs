using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Money moved to savings is seen in a checking export or by bank sync. It counts once.</summary>
public sealed class SavingsTransferTests : IDisposable
{
    private static readonly DateOnly Set = new(2026, 11, 1);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public SavingsTransferTests()
    {
        _database = new WaypointDatabase(_path);
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 100000, Set));
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Savings", AccountKind.Savings, 100000, Set));
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam", AccountKind.Cushion, 50000, Set));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private BudgetAccount Account(AccountKind kind) => _database.GetCurrentAccounts(Set.AddDays(20)).Single(account => account.Kind == kind);

    private long Savings() => Account(AccountKind.Savings).BalanceCents;

    private static BankTransferRow Synced(string id, DateOnly on, long cents, string description = "ONLINE TRANSFER TO NORTHWIND SAVINGS") => new(id, on, cents, description);

    private static CheckingRow Exported(DateOnly on, long cents, string description = "ONLINE TRANSFER TO NORTHWIND SAVINGS") => new(on, description, cents, CheckingKind.Other);

    [Fact]
    public void A_transfer_bank_sync_saw_moves_money_to_savings_like_an_export_row()
    {
        _database.ImportChecking([Exported(Set.AddDays(3), -20000)]);
        var exported = Savings();

        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(10), 20000)], Set.AddDays(11));

        Assert.Equal((120000, 140000), (exported, Savings()));
    }

    [Fact]
    public void Money_bank_sync_saw_come_back_from_savings_comes_off_it()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 20000), Synced("txn_b", Set.AddDays(9), -5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS")], Set.AddDays(10));

        Assert.Equal(115000, Savings());
    }

    [Fact]
    public void Bank_sync_reading_the_same_rows_again_counts_them_once()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 20000)], Set.AddDays(6));
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 20000), Synced("txn_b", Set.AddDays(12), 20000)], Set.AddDays(13));
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 20000), Synced("txn_b", Set.AddDays(12), 20000)], Set.AddDays(13));

        Assert.Equal(140000, Savings());
    }

    [Fact]
    public void The_same_transfer_in_a_checking_export_and_bank_sync_counts_once_whichever_came_first()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(6), 20000, "Online Transfer To Northwind Savings"), Synced("txn_b", Set.AddDays(8), -5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS")], Set.AddDays(9));
        _database.ImportChecking([Exported(Set.AddDays(5), -20000), Exported(Set.AddDays(9), 5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS")]);

        Assert.Equal((85000, 115000), (Account(AccountKind.Checking).BalanceCents, Savings()));
    }

    [Fact]
    public void Other_money_bank_sync_saw_leave_checking_is_not_taken_for_savings()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 20000, "RENT PAYMENT ACME APTS"), Synced("txn_b", Set.AddDays(6), 12000, "FABRIKAM INV TRANSFER")], Set.AddDays(7));

        Assert.Equal((100000, 62000), (Savings(), Account(AccountKind.Cushion).BalanceCents));
    }

    [Fact]
    public void A_savings_balance_read_straight_from_the_bank_already_holds_what_bank_sync_saw_leave_checking()
    {
        _database.RecordBankTransfers([Synced("txn_a", Set.AddDays(5), 20000)], Set.AddDays(6));
        _database.SetBalanceFromBank("Northwind Savings", AccountKind.Savings, 120000, new DateTimeOffset(Set.AddDays(6).ToDateTime(new TimeOnly(9, 0))));

        Assert.Equal(120000, Savings());
    }
}
