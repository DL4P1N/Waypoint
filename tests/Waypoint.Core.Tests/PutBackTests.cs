using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// Putting a good backup in place of a database that can't be opened. The file that couldn't be opened is always kept,
/// and being killed at any point leaves a start that finishes the job. Every value is made up.
/// </summary>
public sealed class PutBackTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-putback-{Guid.NewGuid():N}");
    private readonly string _path;

    public PutBackTests()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    private static void AddTask(WaypointDatabase database, string title) =>
        database.CompleteCapture(database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);

    /// <summary>A database with one backup, then damaged: the file is text, with a log beside it.</summary>
    private BackupFile DamagedWithABackup(Action<WaypointDatabase>? before = null)
    {
        var database = new WaypointDatabase(_path);
        before?.Invoke(database);
        AddTask(database, "Made up errand");
        database.BackUpNow(Now);
        AddTask(database, "Made up call");
        Damage();
        return Assert.Single(database.GetBackups());
    }

    private void Damage()
    {
        SqliteConnection.ClearAllPools();
        File.WriteAllText(_path, "This was a database once, and now it is only made up words.");
        File.WriteAllText(_path + "-wal", "made up log");
    }

    private string[] SetAside(string ending) => Directory.GetFiles(_folder, $"waypoint-unreadable-*{ending}");

    private void AssertPutBack()
    {
        Assert.Equal("Made up errand", Assert.Single(new WaypointDatabase(_path).GetOpenItems()).Title);
        Assert.Equal("This was a database once, and now it is only made up words.", File.ReadAllText(Assert.Single(SetAside(".db"))));
        Assert.Equal("made up log", File.ReadAllText(Assert.Single(SetAside(".db-wal"))));
        Assert.Empty(Directory.GetFiles(_folder, "*.putback*"));
        Assert.Empty(Directory.GetFiles(_folder, "*.restoring*"));
    }

    [Fact]
    public void ADamagedDatabaseDoesNotOpenAndSaysSoPlainly()
    {
        DamagedWithABackup();

        var problem = Assert.ThrowsAny<Exception>(() => new WaypointDatabase(_path));

        Assert.True(OpenProblem.From(problem).BackupHelps);
        Assert.Contains("damaged", OpenProblem.From(problem).Text);
    }

    [Theory]
    [InlineData(5, false)]
    [InlineData(6, false)]
    [InlineData(8, false)]
    [InlineData(13, false)]
    [InlineData(11, true)]
    [InlineData(26, true)]
    [InlineData(1, true)]
    public void ABackupIsOnlyOfferedWhenItWouldHelp(int code, bool helps)
    {
        var problem = OpenProblem.From(new SqliteException("made up", code));

        Assert.Equal(helps, problem.BackupHelps);
        Assert.EndsWith(".", problem.Text);
        Assert.DoesNotContain("made up", problem.Text);
    }

    [Fact]
    public void TheBackupGoesInAndTheDamagedFileIsKept()
    {
        var backup = DamagedWithABackup();

        var result = WaypointDatabase.PutBack(_path, backup);

        AssertPutBack();
        Assert.Equal(Assert.Single(SetAside(".db")), result.SetAside);
        Assert.False(result.SyncTurnedOff);
        Assert.True(File.Exists(backup.Path));
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    public void KilledPartwayTheNextStartFinishesIt(int moved)
    {
        var backup = DamagedWithABackup();
        WaypointDatabase.PreparePutBack(_path, backup);
        var aside = WaypointDatabase.SetAsidePath(_path);
        foreach (var ending in new[] { "-wal", "" }.Take(moved))
        {
            File.Move(_path + ending, aside + ending);
        }

        Assert.NotNull(WaypointDatabase.FinishPutBack(_path));

        AssertPutBack();
        Assert.Null(WaypointDatabase.FinishPutBack(_path));
    }

    [Fact]
    public void KilledWhileGettingReadyLeavesEverythingWhereItWas()
    {
        DamagedWithABackup();
        File.WriteAllText(_path + ".restoring", "half a copy");

        Assert.Null(WaypointDatabase.FinishPutBack(_path));

        Assert.True(File.Exists(_path));
        Assert.Empty(SetAside(""));
    }

    [Fact]
    public void ADamagedBackupIsPassedOverForTheNextGoodOne()
    {
        var good = DamagedWithABackup();
        File.WriteAllText(Path.Combine(_folder, "backups", "waypoint-2026-12-09-090000.db"), "a made up damaged backup, long enough to have a header");

        Assert.Equal(good.Path, WaypointDatabase.NewestGoodBackup(_path)?.Path);
        Assert.Null(WaypointDatabase.NewestGoodBackup(_path, [good.Path]));
        Assert.Null(WaypointDatabase.NewestGoodBackup(Path.Combine(_folder, "nowhere", "waypoint.db")));
    }

    [Fact]
    public void ABackupThatCannotBeUsedChangesNothing()
    {
        var backup = DamagedWithABackup();
        using (var connection = new SqliteConnection($"Data Source={backup.Path};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "DROP TABLE item_history; CREATE VIEW item_history AS SELECT 1 AS id;";
            command.ExecuteNonQuery();
        }

        Assert.Throws<BackupNotUsableException>(() => WaypointDatabase.PutBack(_path, backup));

        Assert.True(File.Exists(_path));
        Assert.Empty(SetAside(""));
        Assert.Empty(Directory.GetFiles(_folder, "*.putback*"));
        Assert.Empty(Directory.GetFiles(_folder, "*.restoring*"));
    }

    /// <summary>
    /// The phone may have newer changes than the backup, and nothing says what the damaged file held. So the backup's
    /// rows keep their own stamps, and the phone's newer ones win, but every feed is read again from the start.
    /// </summary>
    [Fact]
    public void WithAPhonePairedItsNewerChangesStillWin()
    {
        WaypointDatabase? first = null;
        var backup = DamagedWithABackup(database =>
        {
            first = database;
            database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        });
        SyncIdentity.NewGroup(Device, "Made up PC", [1, 2, 3]).Save(Path.Combine(_folder, SyncIdentity.FileName));
        string born, epoch;
        using (var connection = new SqliteConnection($"Data Source={backup.Path};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "SELECT (SELECT born FROM sync_rows WHERE table_name = 'items') || ' ' || (SELECT epoch FROM sync_clock)";
            var read = ((string)command.ExecuteScalar()!).Split(' ');
            (born, epoch) = (read[0], read[1]);
        }

        var result = WaypointDatabase.PutBack(_path, backup);

        Assert.False(result.SyncTurnedOff);
        var database = new WaypointDatabase(_path);
        Assert.Equal(born, Assert.Single(database.ReadAllSyncRecords(), record => record.Table == "items").Born);
        Assert.NotEqual(epoch, database.SyncClock.Epoch);
        Assert.Equal(Device[..8], database.SyncClock.Device);
        Assert.True(File.Exists(Path.Combine(_folder, SyncIdentity.FileName)));
    }

    [Fact]
    public void ABackupFromBeforeThePhoneWasPairedLeavesSyncOffRatherThanDoublingEverything()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            // With sync on at every open there's no backup from before sync to put back.
            return;
        }

        var backup = DamagedWithABackup();
        SyncIdentity.NewGroup(Device, "Made up PC", [1, 2, 3]).Save(Path.Combine(_folder, SyncIdentity.FileName));

        var result = WaypointDatabase.PutBack(_path, backup);

        Assert.True(result.SyncTurnedOff);
        Assert.False(File.Exists(Path.Combine(_folder, SyncIdentity.FileName)));
        Assert.Single(Directory.GetFiles(_folder, "sync-unpaired-*.json"));
    }
}
