using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Money moved to the cushion is seen in a checking export. It counts once.</summary>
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
}
